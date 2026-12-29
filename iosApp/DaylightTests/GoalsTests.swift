import Foundation
import Testing
@testable import Daylight

/// What goals say and how they are managed, over a real library.
@MainActor struct GoalsTests {
    private func goals(_ library: TestLibrary) async throws -> [Goal] {
        await library.app.readGoals()
        return try #require(library.app.goals)
    }

    /// The placement week of Release 2: 6 of 8 now, 4 at the same point last week.
    @Test func thePlacementWeek() async throws {
        let library = try TestLibrary()
        let list = try library.list("Placement")
        let before = try (0..<6).map { try library.task("Earlier \($0)", ["listId": list, "deadline": ["date": library.day(1)]]) }
        for id in before.prefix(4) { try library.done(id) }
        library.age(2)
        for id in before.suffix(2) { try library.done(id) }
        library.age(5)
        let app = library.app
        try #require(app.saveGoal(GoalDraft(metric: "finish", target: 8, period: "week", listId: list)))
        #expect(app.message?.text == "Goal added")
        let tasks = try (0..<8).map { try library.task("Placement \($0)", ["listId": list, "deadline": ["date": library.day(1)]]) }
        for id in tasks.prefix(6) { try library.done(id) }
        var goal = try #require(try await goals(library).first)
        #expect(app.sentence(goal.draft) == "Finish 8 Placement tasks each week")
        #expect(app.progressText(goal) == "6 of 8 · 75%")
        #expect(app.comparedText(goal) == "2 more than this time last week" && goal.compared?.value == 4)
        #expect(app.standing(goal) == nil)
        #expect(goal.result.open.sorted() == tasks.suffix(2).sorted())
        // Planning time for one that is left changes the plan and not the count. Undo puts the plan back.
        func minutes() -> Int { app.report(app.now, app.now.daysLater(1)).minutes }
        #expect(minutes() == 0)
        try #require(app.send("scheduleBlocks", ["ids": [tasks[6]], "block": library.block(1)], toast: "Work planned"))
        #expect(minutes() == 60)
        goal = try #require(try await goals(library).first)
        #expect(app.progressText(goal) == "6 of 8 · 75%")
        await app.undoMessage()
        #expect(minutes() == 0)
        goal = try #require(try await goals(library).first)
        #expect(app.progressText(goal) == "6 of 8 · 75%" && app.comparedText(goal) == "2 more than this time last week")
    }

    @Test func everyGoalIsOnePlainSentence() throws {
        let library = try TestLibrary()
        let app = library.app
        let list = try library.list("Placement")
        func says(_ draft: GoalDraft, _ sentence: String) { #expect(app.sentence(draft) == sentence) }
        says(GoalDraft(metric: "finish", target: 3, period: "day", atMost: true, tag: "uni", priority: "high"), "Finish at most 3 high-priority tasks tagged #uni each day")
        says(GoalDraft(metric: "finish", target: 1, period: "week", priority: "none"), "Finish 1 task without a priority each week")
        says(GoalDraft(metric: "deadlines", target: 95, period: "month", listId: list), "Meet 95% of Placement deadlines each month")
        says(GoalDraft(metric: "deadlines", target: 100, period: "week"), "Meet every deadline each week")
        says(GoalDraft(metric: "planned", target: 375, period: "week"), "Plan at least 6h 15m of work each week")
        says(GoalDraft(metric: "overload", target: 1, period: "week", atMost: true), "At most 1 overloaded day each week")
        says(GoalDraft(metric: "overload", target: 0, period: "month", atMost: true), "No overloaded days each month")
        says(GoalDraft(metric: "finish", target: 1, period: "custom", start: "2026-12-07", end: "2027-01-05"), "Finish 1 task from 7 Dec to 5 Jan")
    }

    @Test func aTrackerKeepsItsOneGoal() async throws {
        let library = try TestLibrary()
        let app = library.app
        let water = try #require(app.state.tracking.starters.first { $0.starterKind == "water" })
        try #require(app.send("saveTracker", ["tracker": water.payload]))
        let id = try #require(app.state.tracking.trackers.first).id
        try #require(app.send("logEntry", ["trackerId": id, "values": [["fieldId": "amount", "value": "6", "choices": [String]()] as [String: Any]]]))
        try #require(app.saveGoal(GoalDraft(metric: "tracker", trackerId: id)))
        var goal = try #require(try await goals(library).first)
        #expect(app.sentence(goal.draft) == "Water: at least 8 glasses each day")
        #expect(app.progressText(goal).hasPrefix("6 of 8 glasses"))
        // A new target here is the tracker's own.
        var draft = goal.draft
        draft.target = 6
        try #require(app.saveGoal(draft))
        #expect(app.message?.text == "Goal changed")
        #expect(app.state.tracking.item(id)?.goal?.target == 6)
        goal = try #require(try await goals(library).first)
        #expect(app.standing(goal) == .met)
    }

    /// Whether a target is met and how it compares stand apart, in words.
    @Test func twoSeparateAnswers() async throws {
        let library = try TestLibrary()
        let tasks = try (0..<5).map { try library.task("Task \($0)") }
        try library.done(tasks[0]); try library.done(tasks[1]); try library.done(tasks[2])
        library.age(7)
        let app = library.app
        try #require(app.saveGoal(GoalDraft(metric: "finish", target: 2, period: "week")))
        try #require(app.saveGoal(GoalDraft(metric: "overload", target: 1, period: "week", atMost: true)))
        try #require(app.saveGoal(GoalDraft(metric: "deadlines", target: 90, period: "week")))
        try library.done(tasks[3]); try library.done(tasks[4])
        let all = try await goals(library)
        #expect(app.progressText(all[0]) == "2 of 2 · 100%" && app.standing(all[0]) == .met)
        #expect(app.comparedText(all[0]) == "1 fewer than this time last week")
        #expect(app.standing(all[1]) == .within && app.progressText(all[1]) == "0 days of at most 1")
        #expect(app.progressText(all[2]) == "No deadlines this week" && app.comparedText(all[2]) == "No deadlines last week")
        #expect(app.standing(all[2]) == nil)
    }

    /// A deadline that is still to come is no reason to say that there are none.
    @Test func aComingDeadlineIsNotNoDeadline() async throws {
        let library = try TestLibrary(), app = library.app
        try library.task("Essay", ["deadline": ["date": library.day(1)]])
        try #require(app.saveGoal(GoalDraft(metric: "deadlines", target: 90, period: "week")))
        let goal = try #require(try await goals(library).first)
        #expect(app.progressText(goal) == "No deadlines have passed yet this week")
    }

    /// What the note under a goal says is what the shared core counts.
    @Test func aGoalSaysWhatItCounts() async throws {
        let library = try TestLibrary(), app = library.app
        let essay = try library.task("Essay")
        try library.task("Open step", ["parentId": essay])
        try library.done(try library.task("Step", ["parentId": essay]))
        try library.done(try library.task("Dated step", ["parentId": essay, "deadline": ["date": library.day(0)]]))
        try library.done(try library.task("Shopping"))
        try library.task("Clean", ["block": WorkBlock(date: library.day(0)).payload])
        try #require(app.saveGoal(GoalDraft(metric: "finish", target: 5, period: "week")))
        try #require(app.saveGoal(GoalDraft(metric: "planned", target: 300, period: "week")))
        let all = try await goals(library)
        #expect(all[0].result.value == 2, "The step without a date is left out")
        #expect(Planner.counts("finish") == "A step counts only when it has a date of its own.")
        #expect(all[1].result.value == 0)
        #expect(Planner.counts("planned") == "Counts only work with a time of day.")
        #expect(Planner.counts("deadlines") == "Counts only tasks with a deadline, once it was met or has passed.")
        #expect(Planner.counts("tracker") == nil)
    }

    @Test func goalsPinPauseArchiveAndMove() async throws {
        let library = try TestLibrary()
        let app = library.app
        #expect(Planner.goalsNote([]) == "Choose something to follow")
        for n in 1...4 { try #require(app.saveGoal(GoalDraft(metric: "finish", target: Double(n), period: "week"))) }
        func order() async throws -> [Int] { try await goals(library).filter { !$0.archived }.map { Int($0.target ?? 0) } }
        var all = try await goals(library)
        #expect(Planner.goalsNote(all) == "4 goals · Pin one to see it here")
        for goal in all.prefix(3) { app.pin(goal) }
        #expect(app.message?.text == "Goal pinned")
        app.pin(all[3])
        #expect(app.error == "Up to three goals can be pinned. Unpin one first.")
        app.error = nil
        app.moveGoal(all[0].id, to: 1, in: all)
        #expect(app.message?.text == "Goals reordered")
        #expect(try await order() == [2, 1, 3, 4])
        await app.undoMessage()
        #expect(try await order() == [1, 2, 3, 4])
        let count = app.store.lastChange()
        app.moveGoal(all[0].id, to: 0, in: all)
        #expect(app.store.lastChange() == count, "The same place is no change")
        app.pause(all[1])
        all = try await goals(library)
        #expect(app.standing(all[1]) == .paused && app.message?.text == "Goal paused")
        app.pause(all[1])
        #expect(app.message?.text == "Goal resumed")
        #expect(app.archive(all[2]))
        all = try await goals(library)
        #expect(app.message?.text == "Goal archived" && Planner.goalsNote(all) == "2 pinned of 3")
        let away = try #require(all.first { $0.archived })
        #expect(app.archive(away))
        #expect(app.message?.text == "Goal restored")
        #expect(try await order() == [1, 2, 3, 4])
    }

    @Test func aLockedGoalIsNeverShownFromTheLastAnswer() async throws {
        let library = try TestLibrary()
        library.unlock()
        let list = try library.list("Clinic", isPrivate: true)
        try #require(library.app.saveGoal(GoalDraft(metric: "finish", target: 2, period: "week", listId: list)))
        #expect(try await goals(library).count == 1)
        library.app.path = [.profile, .goals]
        library.lock()
        #expect(library.app.goals == nil, "The answer read with Private open goes at once")
        #expect(library.app.path == [.profile, .goals])
        #expect(try await goals(library).isEmpty)
    }

    @Test func anAnswerIsKeptUntilSomethingChanges() async throws {
        let library = try TestLibrary()
        let app = library.app
        let now = Date.now
        library.reopen { now }
        _ = app
        let book = library.app.book
        _ = try await goals(library)
        library.app.reload()
        _ = try await goals(library)
        #expect(book.reads == 1)
        try library.task("Essay")
        #expect(library.app.goals != nil, "The last answer stays while the next is worked out")
        _ = try await goals(library)
        #expect(book.reads == 2)
    }
}
