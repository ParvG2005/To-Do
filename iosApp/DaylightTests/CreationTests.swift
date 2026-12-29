import Foundation
import Testing
@testable import Daylight

/// New task: what is typed, what is set by hand, the draft, and the one save.
@MainActor
struct CreationTests {
    private func path() throws -> String {
        let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return folder.appending(path: "Daylight.sqlite").path
    }
    private func planner() throws -> Planner { Planner(path: try path()) }
    private func add(_ app: Planner, _ title: String, _ fields: [String: Any] = [:]) throws -> String {
        try #require(app.send("createTask", fields.merging(["title": title]) { a, _ in a }))
        return try task(app, title).id
    }
    private func task(_ app: Planner, _ title: String) throws -> Item { try #require(app.state.visible.last { $0.title == title }) }
    private func day(_ app: Planner, _ n: Int) -> String { Dates.day(app.now.daysLater(n)) }
    /// A sheet with `title` typed in it.
    private func form(_ app: Planner, _ title: String, list: String? = nil, parent: String? = nil) -> Creation {
        let form = app.creation(list: list, parent: parent)
        form.task.type(title)
        form.reparse()
        return form
    }

    // MARK: Typed text

    @Test func aTypedDayIsADeadlineUntilOneTapMakesItWork() throws {
        let app = try planner(), form = form(app, "Lab report tomorrow 5pm")
        #expect(form.reading.title == "Lab report")
        #expect(form.reading.due?.date == day(app, 1) && form.reading.due?.time == "17:00")
        #expect(form.reading.work == nil && form.reading.day == day(app, 1))
        form.task.asWork = true
        #expect(form.reading.due == nil && form.reading.work?.date == day(app, 1) && form.reading.work?.time == "17:00")
        form.task.asWork = false
        #expect(form.reading.due?.time == "17:00")
    }

    @Test func aFieldSetByHandWinsAndClearingOneLeavesTheOther() throws {
        let app = try planner(), form = form(app, "Lab report tomorrow 5pm")
        form.task.setDue(Due(date: day(app, 3)))
        form.task.setWork(WorkBlock(date: day(app, 2), time: "09:00"))
        #expect(form.reading.due?.date == day(app, 3))
        form.task.setDue(nil)
        #expect(form.reading.due == nil && form.reading.work?.date == day(app, 2))
        // Its words are the title again, since nothing was read from them.
        #expect(form.reading.title == "Lab report tomorrow 5pm")
    }

    @Test func theDayInPlanTakesATypedTimeAndCanBeRemoved() throws {
        let app = try planner()
        app.creating = Creation(app, parent: nil, start: NewTask(day: day(app, 4)))
        let form = app.creation(list: nil, parent: nil)
        #expect(form.reading.work?.date == day(app, 4) && !form.started)
        form.task.type("Lab report 5pm")
        form.reparse()
        #expect(form.reading.due?.date == day(app, 4))
        form.task.type("Lab report")
        form.reparse()
        form.task.setWork(nil)
        #expect(form.reading.work == nil && form.reading.due == nil)
    }

    @Test func aTypedRepeatShowsItsTime() throws {
        let app = try planner(), form = form(app, "Lab record every friday 5pm")
        var rule = try #require(form.reading.rule)
        #expect(app.label(rule) == "Every week · Fri · 5 PM")
        rule.times = ["09:00", "17:30"]
        #expect(app.label(rule) == "Every week · Fri · 9 AM, 5:30 PM")
        rule.times = []
        #expect(app.label(rule) == "Every week · Fri")
    }

    @Test func hashtagsBecomeTagsAndLeaveTheTitle() throws {
        let app = try planner(), form = form(app, "Essay #os tomorrow")
        form.task.tags = "theory, os"
        #expect(form.reading.title == "Essay")
        #expect(form.task.allTags == ["theory", "os"])
    }

    // MARK: Saving

    @Test func theStudentExampleIsOneSaveAndOneUndo() async throws {
        let app = try planner(), form = form(app, "Operating systems assignment tomorrow 5pm")
        form.task.setWork(WorkBlock(date: day(app, 0), time: "19:00", durationMin: 90))
        let nine = try #require(Calendar.current.date(bySettingHour: 9, minute: 0, second: 0, of: app.now.daysLater(1)))
        let alert = TaskReminder(epochMillis: Int64(nine.timeIntervalSince1970 * 1000), zone: TimeZone.current.identifier)
        form.task.alerts = [alert]
        #expect(form.reading.usual(app.state.settings.alertDefaults) == ["work time", "deadline"])
        #expect(form.save())
        let made = try task(app, "Operating systems assignment")
        #expect(made.deadline?.time == "17:00" && made.blocks.first?.durationMin == 90)
        #expect(made.alerts.contains { $0.epochMillis == alert.epochMillis })
        #expect(!form.save(), "A second tap adds nothing")
        await app.undoMessage()
        #expect(app.state.visible.isEmpty)
    }

    @Test func everyFieldIsSavedTogether() throws {
        let app = try planner()
        let notes = try add(app, "Collect notes"), portal = try add(app, "Submit on the portal")
        try #require(app.send("createList", ["name": "College"]))
        let list = try #require(app.state.folders.first?.id)
        let form = form(app, "Assignment", list: list)
        form.task.priority = "high"
        form.task.notes = "Chapter 4"
        form.task.tags = "os, theory"
        form.task.links = "https://a.example"
        form.task.setDue(Due(date: day(app, 5)))
        form.task.setWork(WorkBlock(date: day(app, 1), time: "10:00"))
        form.task.more = [WorkBlock(date: day(app, 2), time: "10:00")]
        form.task.waitsOn = [notes]
        form.task.holdsUp = [portal]
        form.task.steps = [NewStep(title: "Numericals"), NewStep(title: "Scheduling", depth: 1), NewStep(title: "Round robin", depth: 2), NewStep(title: "Write up")]
        #expect(form.save())
        let made = try task(app, "Assignment")
        #expect(made.listId == list && made.priority == "high" && made.notes == "Chapter 4")
        #expect(made.tags == ["os", "theory"] && made.links == ["https://a.example"] && made.blocks.count == 2)
        #expect(Set(app.state.dependencies.map { $0.from + $0.to }) == [notes + made.id, made.id + portal])
        #expect(try task(app, "Scheduling").parentId == task(app, "Numericals").id)
        #expect(try task(app, "Round robin").parentId == task(app, "Scheduling").id)
        #expect(try task(app, "Write up").parentId == made.id)
    }

    @Test func tenTasksInARowKeepTheListAndDate() throws {
        let app = try planner()
        try #require(app.send("createList", ["name": "College"]))
        let list = try #require(app.state.folders.first?.id)
        let form = app.creation(list: list, parent: nil)
        form.task.setWork(WorkBlock(date: day(app, 1)))
        for n in 1...10 {
            form.task.type("Task \(n)")
            if n == 1 { form.task.priority = "high" }
            #expect(form.save(another: true))
            #expect(!form.save(another: true), "Nothing is typed yet")
        }
        #expect(app.state.visible.count == 10)
        #expect(app.state.visible.allSatisfy { $0.listId == list && $0.blocks.first?.date == day(app, 1) })
        #expect(try task(app, "Task 1").priority == "high" && task(app, "Task 2").priority == "none")
        #expect(app.message?.text == "“Task 10” added")
        #expect(!form.started, "The list and date carried over are nothing to lose")
    }

    @Test func addAnotherCarriesAChosenDayThatTypedTextReplaces() throws {
        let app = try planner(), form = form(app, "Buy flowers")
        form.task.setWork(WorkBlock(date: day(app, 5), time: "09:00"))
        #expect(form.save(another: true))
        #expect(form.reading.work == WorkBlock(date: day(app, 5)), "The day, without its hour")
        form.task.type("Client call tomorrow 3-4pm")
        form.reparse()
        #expect(form.reading.work?.date == day(app, 1) && form.reading.work?.time == "15:00" && form.reading.work?.durationMin == 60)
        #expect(form.save(another: true))
        #expect(form.reading.work?.date == day(app, 5), "The chosen day stays, not the typed one")
        let call = try task(app, "Client call")
        #expect(call.blocks.map(\.date) == [day(app, 1)] && call.blocks.first?.time == "15:00")
    }

    @Test func aDayThatWasOnlyTypedIsNotCarried() throws {
        let app = try planner(), form = form(app, "Client call tomorrow 3-4pm")
        #expect(form.save(another: true))
        #expect(form.reading.work == nil && form.reading.due == nil)
        form.task.type("Essay tomorrow")
        form.reparse()
        form.task.asWork = true
        #expect(form.reading.work?.date == day(app, 1))
        #expect(form.save(another: true))
        #expect(form.reading.work == nil && !form.started)
    }

    @Test func theDayOfPlanIsCarriedWithoutItsHourUntilItIsRemoved() throws {
        let app = try planner()
        app.creating = Creation(app, parent: nil, start: NewTask(day: day(app, 4), hour: "13:00"))
        let form = app.creation(list: nil, parent: nil)
        form.task.type("Client call tomorrow 3-4pm")
        #expect(form.save(another: true))
        #expect(form.reading.work == WorkBlock(date: day(app, 4)))
        form.task.type("Read")
        form.task.setWork(nil)
        #expect(form.save(another: true))
        #expect(form.reading.work == nil)
    }

    @Test func aTypedWeekdayMovesTheDayOfPlan() throws {
        let app = try planner()
        app.creating = Creation(app, parent: nil, start: NewTask(day: day(app, 0)))
        let form = app.creation(list: nil, parent: nil), name = app.now.daysLater(2).label("EEE").lowercased()
        form.task.type("Gym every \(name)")
        form.reparse()
        #expect(form.reading.rule?.weekdays.count == 1)
        #expect(form.reading.work?.date == day(app, 2), "\(form.reading)")
        form.task.type("Gym every day")
        form.reparse()
        #expect(form.reading.work?.date == day(app, 0))
        form.task.type("Gym every \(name)")
        #expect(form.save())
        let made = try task(app, "Gym"), next = try #require(made.nextOccurrenceId)
        #expect(next.hasSuffix(day(app, 2)) && app.blocks(made.id, occurrence: next).map(\.date) == [day(app, 2)], "\(made)")
    }

    /// The start of the repeat, its work and its deadline all move to the first date that fits the words.
    @Test func aTypedRepeatBeginsOnItsFirstDate() throws {
        let app = try planner(), name = app.now.daysLater(3).label("EEE").lowercased()
        func read(_ title: String) -> Reading { let form = form(app, title); form.reparse(); return form.reading }
        let lecture = read("Lecture tomorrow 9am for 1h every \(name)")
        #expect(lecture.work?.date == day(app, 3) && lecture.work?.time == "09:00" && lecture.rule?.startDate == day(app, 3))
        let rent = read("Rent tomorrow every \(name)")
        #expect(rent.due?.date == day(app, 3) && rent.rule?.startDate == day(app, 3))
        let bill = read("Bill tomorrow every month on 5th")
        #expect(bill.due?.date.hasSuffix("-05") == true && bill.rule?.startDate == bill.due?.date)
        // A date chosen by hand stays, as does a rule.
        let chosen = form(app, "Rent every \(name)")
        chosen.task.setWork(WorkBlock(date: day(app, 1)))
        chosen.reparse()
        #expect(chosen.reading.work?.date == day(app, 1) && chosen.reading.rule?.startDate == day(app, 0))
    }

    /// From a later day of Plan the work once fell that many days after each date.
    @Test func aTypedRepeatStartsOnTheDayOfPlan() throws {
        let app = try planner()
        app.creating = Creation(app, parent: nil, start: NewTask(day: day(app, 4)))
        let form = app.creation(list: nil, parent: nil)
        form.task.type("Stretch every day")
        #expect(form.save())
        let made = try task(app, "Stretch"), next = try #require(made.nextOccurrenceId)
        #expect(next.hasSuffix(day(app, 4)) && app.blocks(made.id, occurrence: next).map(\.date) == [day(app, 4)], "\(made)")
    }

    // MARK: Subtasks

    @Test func subtasksNestAndComeBackOutWithWhatIsUnderThem() {
        var steps = ["A", "B", "C", "D"].map { NewStep(title: $0) }
        #expect(steps.above(0) == nil && steps.above(1)?.title == "A")
        steps.nest(1, by: 1)
        steps.nest(2, by: 1); steps.nest(2, by: 1)
        #expect(steps.map(\.depth) == [0, 1, 2, 0])
        #expect(steps.branchEnd(0) == 3)
        steps.nest(1, by: -1)
        #expect(steps.map(\.depth) == [0, 0, 1, 0])
    }

    // MARK: Draft

    @Test func aDraftComesBackAfterTheAppIsClosed() throws {
        let path = try path(), app = Planner(path: path), form = form(app, "Essay tomorrow")
        form.task.priority = "high"
        form.task.steps = [NewStep(title: "Outline")]
        form.keep()
        let again = Planner(path: path).creation(list: nil, parent: nil)
        #expect(again.task == form.task)
        #expect(again.reading.due?.date == day(app, 1))
        #expect(form.save())
        #expect(Planner(path: path).unfinished() == nil, "An added task leaves no draft")
    }

    @Test func aDraftFromAnOlderVersionKeepsWhatItHas() {
        #expect(NewTask.read(#"{"title":"Essay","later":1}"#)?.title == "Essay")
        #expect(NewTask.read("not a draft") == nil)
    }

    @Test func aStepNeverReplacesTheDraft() throws {
        let app = try planner(), parent = try add(app, "Assignment")
        form(app, "Essay").keep()
        app.creating = nil
        form(app, "Outline", parent: parent).keep()
        app.creating = nil
        #expect(app.creation(list: nil, parent: nil).task.title == "Essay")
    }

    @Test func discardingAStepKeepsTheTaskDraftAndADiscardedTaskIsNotWrittenAgain() throws {
        let app = try planner(), parent = try add(app, "Assignment")
        form(app, "Essay").keep()
        app.creating = nil
        form(app, "Outline", parent: parent).discard()
        #expect(app.unfinished()?.title == "Essay")
        app.creating = nil
        let essay = app.creation(list: nil, parent: nil)
        essay.discard()
        essay.task.notes = "Typed just before Discard"
        essay.keep()
        #expect(app.unfinished() == nil)
    }

    // MARK: Layout

    @Test func theLayoutIsRememberedAndLosesNothing() throws {
        defer { Creation.resetLayout() }
        Creation.resetLayout()
        let app = try planner(), form = form(app, "Essay tomorrow")
        #expect(form.allFields, "The first time shows every field")
        form.task.notes = "Chapter 4"
        let before = form.task
        form.switchLayout()
        #expect(!form.allFields && form.task == before)
        app.creating = nil
        #expect(!app.creation(list: nil, parent: nil).allFields)
    }

    // MARK: Editing a deadline

    /// "Lab record", due the evening of every day from tomorrow, and the ids of its first three dates.
    private func series(_ app: Planner) throws -> (id: String, dates: [String]) {
        let rule = RepeatRule(startDate: day(app, 1))
        let id = try add(app, "Lab record", ["repeatRule": rule.payload, "deadline": ["date": day(app, 1), "time": "17:00"]])
        return (id, (1...3).map { id + "@" + day(app, $0) })
    }
    private func dues(_ app: Planner, _ id: String, _ dates: [String]) -> [String?] {
        dates.map { app.deadline(id, occurrence: $0)?.deadline?.date }
    }

    @Test func aRepeatingTasksDeadlineChangesForOneDateTheFutureOrAll() async throws {
        let app = try planner(), (id, dates) = try series(app)
        #expect(dues(app, id, dates) == [day(app, 1), day(app, 2), day(app, 3)])
        #expect(app.deadline(id)?.occurrenceId == dates[0], "With no date given it is the next one")
        #expect(app.setDeadline(id, Due(date: day(app, 9)), occurrence: dates[1], scope: "one"))
        #expect(dues(app, id, dates) == [day(app, 1), day(app, 9), day(app, 3)])
        #expect(app.setDeadline(id, nil, occurrence: dates[1], scope: "future"))
        #expect(dues(app, id, dates) == [day(app, 1), nil, nil])
        #expect(app.message?.text == "Deadline removed")
        await app.undoMessage()
        #expect(dues(app, id, dates) == [day(app, 1), day(app, 9), day(app, 3)])
        #expect(app.setDeadline(id, nil, occurrence: dates[0], scope: "all"))
        #expect(app.deadline(id, occurrence: dates[0])?.deadline == nil)
    }

    @Test func theHistoryTellsEveryChangeToTheDeadlineInOrder() throws {
        let app = try planner(), id = try add(app, "Lab record")
        let saved = try #require(JSONSerialization.jsonObject(with: Data(app.store.snapshot().utf8)) as? [String: Any])
        var fields = try #require((saved["tasks"] as? [[String: Any]])?.first { $0["id"] as? String == id })
        let a = ["date": "2027-01-08"], b = ["date": "2027-01-15", "time": "17:00"]
        func item(_ fields: [String: Any]) throws -> Item { try JSONDecoder().decode(Item.self, from: JSONSerialization.data(withJSONObject: fields)) }
        #expect(try item(fields).deadlineHistory.isEmpty, "Both lists are left out while they are empty")
        fields["deadlineMoves"] = [["at": 1, "from": a, "to": b], ["at": 3, "from": b, "to": NSNull()]]
        fields["otherDeadlineMoves"] = [["at": 6, "from": a, "to": b, "scope": "all"], ["at": 2, "from": NSNull(), "to": a, "scope": "future"],
                                        ["at": 5, "from": NSNull(), "to": a, "scope": "all"], ["at": 4, "from": a, "to": NSNull(), "scope": "all"]]
        #expect(try item(fields).deadlineHistory.map(app.label) == [
            "Deadline changed from Fri 8 Jan to Fri 15 Jan 5 PM", "Deadline set to Fri 8 Jan for this and future dates",
            "Deadline removed, was Fri 15 Jan 5 PM", "Deadline removed for all dates, was Fri 8 Jan",
            "Deadline set to Fri 8 Jan for all dates", "Deadline changed from Fri 8 Jan to Fri 15 Jan 5 PM for all dates"])
    }

    @Test func theHistoryOfOneDateOfARepeatTellsWhenItsDeadlineCameBack() throws {
        let app = try planner(), (id, dates) = try series(app)
        #expect(app.setDeadline(id, nil, occurrence: dates[0], scope: "one"))
        #expect(app.setDeadline(id, Due(date: day(app, 9)), occurrence: dates[0], scope: "one"))
        let item = try #require(app.state.item(id)), lines = app.history(item).map(\.text)
        #expect(lines.contains { $0.hasPrefix("Deadline removed, was") }, "\(lines)")
        #expect(lines.contains { $0.hasPrefix("Deadline set to") }, "\(lines)")
    }

    @Test func theHistoryNamesDatesThatStayTrueLater() throws {
        let app = try planner(), today = Due(date: day(app, 0), time: "23:00"), next = Due(date: day(app, 1), time: "23:00")
        func date(_ n: Int) -> String { app.now.daysLater(n).label("EEE d MMM") }
        #expect(app.label(DeadlineMove(at: 1, from: today, to: next)) == "Deadline changed from \(date(0)) 11 PM to \(date(1)) 11 PM")
        #expect(app.label(DeadlineMove(at: 1, from: Due(date: day(app, -1)), to: nil)) == "Deadline removed, was \(date(-1))")
    }

    @Test func aDeadlineSaysWhenItIsSoonOverdueOrMissedByTheWork() throws {
        let app = try planner()
        let near = try add(app, "Near", ["deadline": ["date": day(app, 1)]]), late = try add(app, "Late", ["deadline": ["date": day(app, -1)]])
        let far = try add(app, "Far", ["deadline": ["date": day(app, 5)], "block": WorkBlock(date: day(app, 6), time: "10:00").payload])
        #expect(app.deadline(near)?.dueSoon == true && app.state.item(near)?.dueSoon == true)
        #expect(app.deadline(late)?.overdue == true && app.deadline(late)?.dueSoon == false)
        #expect(app.deadline(far)?.endsLate == true && app.deadline(far)?.dueSoon == false)
    }

    @Test func whatIsUnderASubtaskWithoutANameMovesUp() {
        var task = NewTask()
        task.steps = [NewStep(title: "Pack"), NewStep(), NewStep(title: "Tickets", depth: 1), NewStep(title: "Seats", depth: 2)]
        #expect(task.tree.map { $0["title"] as? String } == ["Pack", "Tickets"])
        #expect((task.tree.last?["steps"] as? [[String: Any]])?.map { $0["title"] as? String } == ["Seats"])
    }

    /// Fields of several lines get Return as a line break. Every key is seen on its own, however fast they come.
    @Test func returnIsToldFromPastedLines() {
        #expect("Boxes\n".isReturn(after: "Boxes") && "Bo\nxes".isReturn(after: "Boxes") && "\n".isReturn(after: ""))
        #expect("Boxes\n\n".isReturn(after: "Boxes\n"))
        #expect(!"Boxes".isReturn(after: "Boxe") && !"Boxes\nV".isReturn(after: "Boxes\n"))
        #expect(!"Boxes\nVan".isReturn(after: "") && !"Boxes Van\n".isReturn(after: "Boxes ") && !"Milk\n".isReturn(after: ""))
        #expect("Boxes\r\n Van\n".oneLine == "Boxes Van")
        #expect("Boxes ".oneLine == "Boxes ")
    }
}
