import Foundation
import SwiftUI
import Testing
@testable import Daylight

/// Moving planned work, the two warnings, capacity and working hours, and the two routines on Today.
@MainActor
struct CalendarTests {
    /// Tue 15 Dec 2026, 10:05.
    private static let clock = Dates.format("yyyy-MM-dd HH:mm").date(from: "2026-12-15 10:05")!
    private let day = "2026-12-15"
    private func planner(at now: Date = clock) throws -> Planner {
        let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let app = Planner(path: folder.appending(path: "Daylight.sqlite").path, clock: { now })
        #expect(app.send("settings", ["timeFormat": "12", "firstWeekday": 1]))
        return app
    }
    @discardableResult private func add(_ app: Planner, _ title: String, _ time: String? = nil, _ minutes: Int = 60, on date: String? = nil,
                                        due: Due? = nil, more: [String: Any] = [:]) throws -> String {
        var fields = more
        fields["title"] = title
        if let time { fields["block"] = ["date": date ?? day, "time": time, "durationMin": minutes] }
        fields["deadline"] = due?.fields
        try #require(app.send("createTask", fields))
        return try task(app, title).id
    }
    private func task(_ app: Planner, _ title: String) throws -> Item { try #require(app.state.tasks.last { $0.title == title && $0.deletedAt == nil }) }
    private func planned(_ app: Planner, _ title: String) throws -> String {
        let block = try #require(try task(app, title).blocks.first)
        return "\(block.date) \(block.time ?? "-") \(block.durationMin)"
    }
    private func plan(_ app: Planner, _ date: String? = nil) throws -> PlanDay {
        let at = try #require((date ?? day).planDate)
        return try #require(app.report(at, at).days.first)
    }
    private func event(_ app: Planner, _ title: String, on date: String? = nil, kind: String = "block") throws -> PlanEvent {
        let id = try task(app, title).id
        return try #require(try plan(app, date).events.first { $0.taskId == id && $0.kind == kind })
    }
    private func capacity(_ app: Planner, _ minutes: [Int?]) {
        #expect(app.save(nil) { $0.saveCapacity(minutes: "[" + minutes.map { $0.map(String.init) ?? "null" }.joined(separator: ",") + "]") } != nil)
    }
    private func act(_ app: Planner, _ title: String, _ name: String, on date: String? = nil) throws {
        try #require(app.moveActions(try event(app, title, on: date)).first { $0.name == name }).run()
    }

    // MARK: 1. Capture in an empty hour

    @Test func anEmptyHourCapturesThere() throws {
        let app = try planner()
        app.capture(on: day, at: "15:00")
        #expect(app.isCapturing)
        let form = app.creation(list: nil, parent: nil)
        #expect(form.reading.work?.date == day && form.reading.work?.time == "15:00")
        #expect(!form.started, "An hour filled in for them is not a draft")
        // The next sheet doesn't get the same hour.
        app.modal = nil
        app.creating = nil
        app.capture()
        #expect(app.creation(list: nil, parent: nil).reading.work == nil)
    }
    @Test func anEmptyHourKeepsWhatWasTyped() throws {
        let app = try planner()
        var draft = NewTask(); draft.title = "Lab report"
        app.keepDraft(draft)
        app.capture(on: day, at: "15:00")
        let form = app.creation(list: nil, parent: nil)
        form.reparse()
        #expect(form.reading.title == "Lab report" && form.reading.work?.time == "15:00")
    }

    // MARK: 2. Dragging on the timeline

    @Test func aDragSnapsToQuarterHoursAndKeepsTheBlockInItsDay() throws {
        let app = try planner()
        try add(app, "Essay", "13:00")
        let essay = try event(app, "Essay"), drag = BlockDrag()
        drag.begin(essay, day: day, clock: 780, edge: false, hour: 60, y: 100)
        drag.track(105)
        #expect(!drag.changed, "A few points are not a change")
        drag.track(172)
        #expect(drag.minutes == 75 && drag.length == 60)
        drag.track(-2000)
        #expect(drag.minutes == -780)
        drag.track(5000)
        #expect(drag.minutes == 1425 - 780)
        drag.cancel()
        #expect(drag.event == nil)
        drag.begin(essay, day: day, clock: 780, edge: true, hour: 60, y: 100)
        drag.track(146)
        #expect(drag.length == 105 && drag.minutes == 0)
        drag.track(-500)
        #expect(drag.length == 15)
        // The preview keeps away from the finger and doesn't flicker around one line.
        drag.place(300, in: 800); #expect(!drag.low)
        drag.place(400, in: 800); #expect(drag.low)
        drag.place(350, in: 800); #expect(drag.low)
        drag.place(300, in: 800); #expect(!drag.low)
        #expect(BlockDrag.resizes(essay, at: 55, in: 60) && !BlockDrag.resizes(essay, at: 30, in: 60))
    }
    @Test func droppingABlockSavesItsNewTimeWithUndo() async throws {
        let app = try planner()
        capacity(app, [240, 240, 240, 240, 240, 240, 240])
        try add(app, "Essay", "13:00", due: Due(date: "2026-12-18", time: "17:00"))
        let essay = try event(app, "Essay"), to = Self.clock.at(minute: 14 * 60 + 15)
        let move = try #require(app.previewMove(app.moveOf(essay, to: to)))
        #expect(move.days.map(\.text) == ["1h planned of 4h"])
        #expect(try planned(app, "Essay") == "2026-12-15 13:00 60", "A preview saves nothing")
        #expect(app.drop(essay, at: to) == nil)
        #expect(try planned(app, "Essay") == "2026-12-15 14:15 60")
        #expect(app.message?.text == "Moved to today 2:15 PM")
        #expect(try task(app, "Essay").deadline?.time == "17:00")
        await app.undoMessage()
        #expect(try planned(app, "Essay") == "2026-12-15 13:00 60")
        #expect(app.drop(try event(app, "Essay"), minutes: 105) == nil)
        #expect(app.message?.text == "Now 1h 45m")
        #expect(try planned(app, "Essay") == "2026-12-15 13:00 105")
    }
    @Test func aMoveSaysWhatItOverlapsAndThatTheDayIsTooFull() throws {
        let app = try planner()
        capacity(app, [240, 240, 60, 240, 240, 240, 240])
        try add(app, "Essay", "13:00")
        try add(app, "Call with Priya", "17:00", 30)
        let move = try #require(app.previewMove(app.moveOf(try event(app, "Essay"), to: Self.clock.at(minute: 17 * 60))))
        #expect(move.overlapText == "Overlaps Call with Priya")
        #expect(move.days.first?.over.overText == "Over by 30m")
        app.saveMove(try event(app, "Essay"), move, scope: "all")
        #expect(app.message?.text == "Moved to today 5 PM · Overlaps Call with Priya · Over by 30m")
    }
    @Test func doneAndLockedWorkStaysWhereItIs() throws {
        let app = try planner()
        let id = try add(app, "Essay", "13:00")
        #expect(try event(app, "Essay").movable)
        app.toggle([id], complete: true)
        #expect(try !event(app, "Essay").movable)
        #expect(app.moveActions(try event(app, "Essay")).isEmpty)
    }
    @Test func aRepeatingBlockAsksWhichDatesMove() throws {
        let app = try planner()
        let id = try add(app, "Yoga", "13:00", more: ["repeatRule": RepeatRule(startDate: day).payload])
        let yoga = try event(app, "Yoga")
        let asked = try #require(app.drop(yoga, at: Self.clock.at(minute: 15 * 60)))
        #expect(try event(app, "Yoga").start.time == "13:00", "Nothing is saved before the answer")
        #expect(app.saveMove(asked.event, asked.move, scope: "one"))
        #expect(try #require(try plan(app).events.first { $0.taskId == id }).start.time == "15:00")
        #expect(try #require(try plan(app, "2026-12-16").events.first { $0.taskId == id }).start.time == "13:00")
    }
    @Test func workPlannedInAnotherZoneKeepsIt() throws {
        let app = try planner()
        let zone = TimeZone.current.identifier == "Asia/Tokyo" ? "Europe/London" : "Asia/Tokyo"
        try #require(app.send("createTask", ["title": "Call", "block": ["date": day, "time": "18:00", "zone": zone, "durationMin": 60]]))
        let id = try task(app, "Call").id
        func find() throws -> PlanEvent {
            try #require(["2026-12-14", day, "2026-12-16"].lazy.compactMap { try? plan(app, $0).events.first { $0.taskId == id } }.first)
        }
        let before = try find()
        let to = before.start.localDate.addingTimeInterval(900)
        #expect(app.drop(before, at: to) == nil)
        #expect(try task(app, "Call").blocks.first?.zone == zone && task(app, "Call").blocks.first?.time == "18:15")
        #expect(try find().start.localDate == to)
        #expect(app.message?.text.hasSuffix(Dates.clock(to, "12")) == true, "The message names the time on this phone")
    }

    // MARK: 3. The same without dragging

    @Test func theSheetStepsThroughDaysQuartersAndLengths() throws {
        let app = try planner()
        try add(app, "Essay", "13:05", 50)
        var draft = MoveDraft(try event(app, "Essay"))
        draft.time(1); #expect(draft.start.label("HH:mm") == "13:15")
        draft.time(-1); #expect(draft.start.label("HH:mm") == "13:00")
        draft.day(1); #expect(Dates.day(draft.start) == "2026-12-16" && draft.start.label("HH:mm") == "13:00")
        draft.length(1); #expect(draft.minutes == 60)
        draft.length(-1); draft.length(-1); draft.length(-1); draft.length(-1); draft.length(-1)
        #expect(draft.minutes == 15)
        draft.start = Self.clock.at(minute: 0)
        draft.time(-1); #expect(Dates.day(draft.start) == "2026-12-14" && draft.start.label("HH:mm") == "23:45")
        #expect(app.dueText(Due(date: "2026-12-18", time: "17:00"), soon: false) == "Due Fri 5 PM")
    }
    @Test func voiceOverHasAnActionForEveryDrag() throws {
        let app = try planner()
        try add(app, "Essay", "13:00")
        for (name, after) in [("Move 15 minutes later", "2026-12-15 13:15 60"), ("Move 15 minutes earlier", "2026-12-15 13:00 60"),
                              ("Make 15 minutes longer", "2026-12-15 13:00 75"), ("Make 15 minutes shorter", "2026-12-15 13:00 60")] {
            try act(app, "Essay", name)
            #expect(try planned(app, "Essay") == after, "\(name)")
        }
        try act(app, "Essay", "Move to the next day")
        #expect(try planned(app, "Essay") == "2026-12-16 13:00 60")
        #expect(app.message?.text == "Moved to tomorrow 1 PM")
        try act(app, "Essay", "Move to the previous day", on: "2026-12-16")
        #expect(try planned(app, "Essay") == "2026-12-15 13:00 60")
    }

    /// The second one can come before the page shows the first.
    @Test func twoQuickMovesOfABlockBothCount() throws {
        let app = try planner()
        func twice(_ title: String, _ name: String) throws {
            let action = try #require(app.moveActions(try event(app, title)).first { $0.name == name })
            action.run(); action.run()
        }
        try add(app, "Essay", "13:00")
        try twice("Essay", "Move 15 minutes later")
        #expect(try planned(app, "Essay") == "2026-12-15 13:30 60")
        try twice("Essay", "Make 15 minutes longer")
        #expect(try planned(app, "Essay") == "2026-12-15 13:30 90")
        try twice("Essay", "Move to the next day")
        #expect(try planned(app, "Essay") == "2026-12-17 13:30 90")
        try add(app, "Call", "09:00", 30)
        try twice("Call", "Make 15 minutes shorter")
        #expect(try planned(app, "Call") == "2026-12-15 09:00 15")
        let gym = try add(app, "Gym", "16:00", more: ["repeatRule": RepeatRule(startDate: day).payload])
        try twice("Gym", "Move 15 minutes later")
        #expect(app.blocks(gym, occurrence: "\(gym)@\(day)").map(\.time) == ["16:30"])
    }

    // MARK: 4. Two warnings

    @Test func anOverlapNamesTheOtherWorkAndOffersChoices() throws {
        let app = try planner()
        capacity(app, [240, 240, 240, 240, 240, 240, 240])
        try add(app, "DSA practice", "16:45")
        try add(app, "Call with Priya", "17:00", 30)
        let today = try plan(app), clash = try #require(Clash.all(today).first)
        #expect(Clash.all(today).count == 1 && today.overBy == 0)
        #expect(app.warningName(clash.mine) == "DSA practice" && app.warningName(clash.other) == "Call with Priya")
        #expect(app.clockSpan(clash.mine) == "4:45 PM–5:45 PM")
        let ways = app.ways(today, clash.mine, clash)
        #expect(ways.move?.title == "Move to 5:30 PM" && ways.shorten?.title == "Shorten to 15m")
        app.saveMove(clash.mine, try #require(ways.move).move, scope: "all")
        #expect(try planned(app, "DSA practice") == "2026-12-15 17:30 60")
        #expect(Clash.all(try plan(app)).isEmpty)
    }
    @Test func aFullDayNamesItsWorkAndOffersChoices() async throws {
        let app = try planner()
        capacity(app, [240, 240, 120, 180, 240, 240, 240])
        try add(app, "Revise operating systems", "11:00", 120, due: Due(date: "2026-12-19"))
        try add(app, "Resume fixes", "15:00", 90)
        let today = try plan(app), revise = try event(app, "Revise operating systems")
        #expect(today.overBy.overText == "Over by 1h 30m" && today.loadText == "3h 30m planned of 2h" && Clash.all(today).isEmpty)
        #expect(app.shortDay(try #require(app.deadline(of: revise))) == "Sat")
        #expect(app.canWait(today.events, on: day)?.id == revise.id)
        let ways = app.ways(today, revise, nil)
        #expect(ways.shorten?.title == "Shorten to 30m" && ways.shorten?.note == "Tuesday becomes 2h of 2h")
        #expect(ways.move?.title == "Move to Wed 16 Dec" && ways.move?.note == "Wednesday becomes 2h of 3h")
        app.saveMove(revise, try #require(ways.move).move, scope: "all")
        #expect(try planned(app, "Revise operating systems") == "2026-12-16 11:00 120")
        #expect(try task(app, "Revise operating systems").deadline?.date == "2026-12-19")
        #expect(try plan(app).minutes == 90 && plan(app, "2026-12-16").minutes == 120)
        await app.undoMessage()
        #expect(try plan(app).minutes == 210 && plan(app, "2026-12-16").minutes == 0)
    }
    @Test func aFullDayStartsOnWorkThatCanWait() throws {
        let app = try planner()
        try add(app, "DBMS exam", "12:00", due: Due(date: day, time: "14:00"))
        try add(app, "Yoga", "13:00", 30, more: ["repeatRule": RepeatRule(startDate: day).payload])
        try add(app, "DSA practice", "15:00")
        let open = try plan(app).events.filter { $0.kind == "block" }
        #expect(app.canWait(open, on: day).map(app.warningName) == "DSA practice")
    }
    @Test func suggestedDaysSkipClosedAndFullOnesAndKeepTheDeadline() throws {
        // Wednesday is closed and Thursday is full, so Friday is next. The work is due on Friday at 12.
        let app = try planner()
        capacity(app, [240, 240, 30, 0, 60, 240, 240])
        try add(app, "Lab", "09:00", 60, on: "2026-12-17")
        let id = try add(app, "Essay", "11:00", due: Due(date: "2026-12-18", time: "12:00"))
        #expect(app.ways(try plan(app), try event(app, "Essay"), nil).move?.title == "Move to Fri 18 Dec")
        #expect(app.setDeadline(id, Due(date: "2026-12-17")))
        let ways = app.ways(try plan(app), try event(app, "Essay"), nil)
        #expect(ways.move == nil && ways.shorten?.title == "Shorten to 30m")
    }
    @Test func lockedPrivateWorkIsOnlyBusyTime() throws {
        let app = try planner()
        app.store.setUnlocked(unlocked: true)
        app.reload()
        #expect(app.send("createList", ["name": "Secret", "isPrivate": true]))
        let secret = try #require(app.state.folders.first { $0.isPrivate }?.id)
        try add(app, "Therapy", "16:00", more: ["listId": secret])
        try add(app, "Essay", "13:00")
        app.store.setUnlocked(unlocked: false)
        app.reload()
        let move = try #require(app.previewMove(app.moveOf(try event(app, "Essay"), to: Self.clock.at(minute: 16 * 60))))
        #expect(move.overlapText == "Overlaps private work")
        app.saveMove(try event(app, "Essay"), move, scope: "all")
        let clash = try #require(Clash.all(try plan(app)).first)
        #expect(app.warningName(clash.mine) == "Essay" && app.warningName(clash.other) == "private work")
        #expect(try plan(app).events.filter(\.locked).allSatisfy { !$0.movable && app.moveActions($0).isEmpty })
    }

    // MARK: 5. Capacity and working hours

    @Test func aDayWithoutACapacityIsNeverFreeOrOver() throws {
        let app = try planner()
        capacity(app, [240, 240, nil, 0, 240, 240, 240])
        #expect(app.state.settings.capacities == [240, 240, nil, 0, 240, 240, 240])
        #expect(try plan(app).load == "0m" && plan(app, "2026-12-16").load == "Day off")
        try add(app, "Essay", "13:00", 600)
        try add(app, "Lab", "09:00", 60, on: "2026-12-16")
        let open = try plan(app), closed = try plan(app, "2026-12-16")
        #expect(open.overBy == 0 && open.loadText == "10h planned · Capacity not set")
        #expect(LoadChart.spoken(open) == "10 hours planned. Capacity not set")
        #expect(closed.overBy == 0 && closed.load == "Closed · 1h" && closed.loadText == "Day off · 1h planned")
        #expect(LoadChart.spoken(try plan(app, "2026-12-17")) == "0 minutes planned against 4 hours capacity")
        #expect(CapacityScreen.label(nil) == "Not set" && CapacityScreen.label(0) == "Day off" && CapacityScreen.label(90) == "1h 30m")
    }
    @Test func suggestionsStayInsideWorkingHours() throws {
        let app = try planner()
        #expect(app.state.settings.workHours == nil)
        #expect(app.save("Working hours saved") { $0.saveWorkHours(start: "09:00", end: "18:00") } != nil)
        #expect(app.state.settings.workHours == .init(start: "09:00", end: "18:00"))
        try add(app, "DSA practice", "16:45", 75)
        try add(app, "Call with Priya", "17:00", 60)
        let today = try plan(app), clash = try #require(Clash.all(today).first)
        // After the call there is no room left today before 6 PM, so the first free time is earlier.
        #expect(app.ways(today, clash.mine, clash).move?.title == "Move to 10:15 AM")
        #expect(app.save(nil) { $0.saveWorkHours(start: "18:00", end: "09:00") } == nil)
        #expect(app.error == "Choose an end time after the start time.")
        #expect(app.save("Working hours off") { $0.saveWorkHours(start: nil, end: nil) } != nil)
        #expect(app.state.settings.workHours == nil)
    }

    // MARK: 6. Dates on rows

    @Test func datesAreShortWithinTheWeekAndNamedBeyondIt() throws {
        let app = try planner()
        func text(_ date: String, _ time: String? = nil) -> String { app.shortDay(Due(date: date, time: time)) }
        #expect(text("2026-12-14", "09:00") == "yesterday 9 AM" && text(day) == "today" && text("2026-12-16", "09:00") == "tomorrow 9 AM")
        #expect(text("2026-12-17") == "Thu" && text("2026-12-21", "17:30") == "Mon 5:30 PM" && text("2026-12-22") == "Tue 22 Dec")
        #expect(app.dueText(Due(date: "2026-12-16", time: "09:00"), soon: true) == "Due soon, tomorrow 9 AM")
    }
    @Test func workThatEndsAfterItsDeadlineSaysSoWithoutBlocking() throws {
        let app = try planner()
        try add(app, "Poster", "13:00", due: Due(date: "2026-12-18", time: "17:00"))
        let poster = try event(app, "Poster")
        #expect(app.drop(poster, at: try #require("2026-12-18".planDate).at(minute: 16 * 60 + 30)) == nil)
        #expect(try planned(app, "Poster") == "2026-12-18 16:30 60")
        #expect(app.message?.text == "Moved to Fri 18 Dec 4:30 PM · Ends after the deadline, Fri 5 PM")
        #expect(try event(app, "Poster", on: "2026-12-18").endsLate == true)
    }
    @Test func theWeekCountsRepeatsWithNoWorkOrDeadline() throws {
        let app = try planner()
        try add(app, "Lab record", more: ["repeatRule": RepeatRule(frequency: "weekly", startDate: "2026-12-18", weekdays: [6], times: ["17:00"]).payload])
        try add(app, "Report", due: Due(date: "2026-12-17"), more: ["repeatRule": RepeatRule(frequency: "weekly", startDate: "2026-12-17", weekdays: [5]).payload])
        let friday = try plan(app, "2026-12-18"), thursday = try plan(app, "2026-12-17")
        #expect(friday.repeats == 1 && friday.deadlines == 0)
        #expect(thursday.repeats == 0 && thursday.deadlines == 1)
    }
    @Test func postponeSaysWhetherTheDeadlineMoves() throws {
        let app = try planner()
        let daily = RepeatRule(startDate: day).payload
        try add(app, "Report", due: Due(date: day), more: ["repeatRule": daily])
        try add(app, "Essay", "13:00", due: Due(date: day, time: "17:00"), more: ["repeatRule": daily])
        try add(app, "Yoga", "07:00", more: ["repeatRule": daily])
        #expect(app.postponeNote(try event(app, "Report", kind: "deadline")) == "The deadline moves with it.")
        #expect(app.postponeNote(try event(app, "Essay")) == "The deadline stays today 5 PM.")
        #expect(app.postponeNote(try event(app, "Yoga")) == nil)
    }

    // MARK: 7. Morning and evening

    @Test func prioritiesBelongToTheirDay() {
        let kept = Routine.keep(["a", "b", "c"], on: day)
        #expect(Routine.priorities(kept, on: day) == ["a", "b", "c"])
        #expect(Routine.priorities(kept, on: "2026-12-16").isEmpty && Routine.priorities("", on: day).isEmpty)
    }
    @Test func theMorningOffersWhatIsOpenAndTheEveningStartsWithTheEndOfWork() throws {
        let app = try planner()
        try add(app, "Essay", "13:00")
        try add(app, "Buy milk")
        let done = try add(app, "Reading", "14:00")
        app.toggle([done], complete: true)
        let offers = app.offers(app.report(app.now, app.now), before: [])
        #expect(offers.map(\.item.title) == ["Essay", "Buy milk"] && offers.map(\.note) == ["1 PM", ""])
        #expect(!app.isEvening)
        #expect(app.save(nil) { $0.saveWorkHours(start: "06:00", end: "10:00") } != nil)
        #expect(app.isEvening)
        #expect(try planner(at: Self.clock.at(minute: 18 * 60)).isEvening)
    }
    @Test func theEveningMovesOnlyWhatWasChosenWithOneUndo() async throws {
        let app = try planner(at: Self.clock.at(minute: 19 * 60))
        capacity(app, [240, 240, 240, 60, 240, 240, 240])
        try add(app, "Essay", "13:00", due: Due(date: "2026-12-18", time: "17:00"))
        try add(app, "Reading", "20:00")
        let yoga = try add(app, "Yoga", "07:00", 30, more: ["repeatRule": RepeatRule(startDate: day).payload])
        try add(app, "Pay fees", due: Due(date: day))
        let left = app.leftovers(try plan(app))
        #expect(left.work.count == 3 && left.rest.map(app.warningName) == ["Pay fees"])
        let chosen = left.work.filter { $0.taskId != yoga }
        #expect(app.moveWork(chosen, to: app.now.daysLater(1)))
        #expect(try planned(app, "Essay") == "2026-12-16 13:00 60" && planned(app, "Reading") == "2026-12-16 20:00 60")
        #expect(try task(app, "Essay").deadline?.date == "2026-12-18" && task(app, "Pay fees").deadline?.date == day)
        #expect(try plan(app).events.contains { $0.taskId == yoga })
        #expect(app.message?.text == "2 moved to tomorrow · That day is over by 1h 30m")
        await app.undoMessage()
        #expect(app.message?.text == "Undone")
        #expect(try planned(app, "Essay") == "2026-12-15 13:00 60" && planned(app, "Reading") == "2026-12-15 20:00 60")
    }

    // MARK: 8. The student's exam week

    @Test func examWeek() async throws {
        // The shared core reads the real clock for what is overdue, so this week starts today.
        let now = Date().at(minute: 9 * 60), today = Dates.day(now), next = Dates.day(now.daysLater(1))
        let app = try planner(at: now)
        for i in 1...8 { try add(app, "Late assignment \(i)", due: Due(date: Dates.day(now.daysLater(-1 - i % 4)))) }
        capacity(app, Array(repeating: 180, count: 7))
        try add(app, "DBMS exam", "12:00", 120, on: today, due: Due(date: today, time: "14:00"))
        try add(app, "Study for algorithms", "15:00", 120, on: today, due: Due(date: Dates.day(now.daysLater(3)), time: "09:00"))
        #expect(app.report(now, now).overdue.filter { app.warningName($0).hasPrefix("Late") }.count == 8)
        let full = try plan(app, today)
        #expect(full.overBy == 60)
        let study = try #require(app.canWait(full.events.filter { $0.kind == "block" }, on: today))
        #expect(app.warningName(study) == "Study for algorithms")
        let move = try #require(app.ways(full, study, nil).move)
        #expect(app.saveMove(study, move.move, scope: "all"))
        #expect(try plan(app, today).minutes == 120 && plan(app, next).minutes == 120)
        #expect(try planned(app, "DBMS exam") == "\(today) 12:00 120" && task(app, "DBMS exam").deadline?.time == "14:00")
        #expect(try task(app, "Study for algorithms").deadline?.time == "09:00")
        await app.undoMessage()
        #expect(try plan(app, today).minutes == 240 && plan(app, next).minutes == 0)
        #expect(try planned(app, "Study for algorithms") == "\(today) 15:00 120")
    }
    /// A planner with this many planned tasks, made in one save, and an essay on today.
    private func library(_ count: Int) throws -> Planner {
        let app = try planner()
        let steps = (1..<count).map { i -> [String: Any] in
            ["title": "Task \(i)", "blocks": [["date": Dates.day(Self.clock.daysLater(i % 14)), "time": String(format: "%02d:00", 8 + i % 10), "durationMin": 30]]]
        }
        try #require(app.create(["title": "Course", "steps": steps], "Added", view: false))
        try add(app, "Essay", "13:00")
        return app
    }
    /// The best of a few tries, as other tests run beside this one.
    private func time(_ tries: Int, _ work: () -> Void) -> Duration {
        let clock = ContinuousClock()
        return (0..<tries).map { _ in clock.measure(work) }.min()!
    }
    /// A drag asks for its preview again and again. How fast a computer is says little, so a small and a ten times larger
    /// library are compared: the time may grow with the tasks, never with their square. The last limit is only for a freeze.
    @Test func aLongLibraryPreviewsQuicklyEnoughToDrag() throws {
        let times = try [40, 400].map { count in
            let app = try library(count)
            let essay = try event(app, "Essay"), request = app.moveOf(essay, to: Self.clock.at(minute: 15 * 60)), today = try plan(app)
            try #require(app.previewMove(request) != nil && app.state.tasks.count == count + 1)
            return (preview: time(10) { _ = app.previewMove(request) }, ways: time(5) { _ = app.ways(today, essay, Clash.all(today).first) })
        }
        #expect(times[1].preview < times[0].preview * 25 && times[1].ways < times[0].ways * 25, "\(times)")
        #expect(times[1].preview < .seconds(1) && times[1].ways < .seconds(2), "\(times)")
    }
}
