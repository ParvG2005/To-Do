import Foundation
import Testing
import UserNotifications
import class DaylightShared.AlertScheduler
@testable import Daylight

/// Logging with one tap, the favourites, and the days of a tracker, over a real library.
@MainActor struct QuickLogTests {
    private func add(_ library: TestLibrary, _ kind: String, _ change: (inout Tracker) -> Void = { _ in }) throws -> Tracker {
        let app = library.app, old = Set(app.state.tracking.trackers.map(\.id))
        var t = try #require(app.state.tracking.starters.first { $0.starterKind == kind })
        change(&t)
        try #require(app.send("saveTracker", ["tracker": t.payload]))
        return try #require(app.state.tracking.trackers.first { !old.contains($0.id) })
    }
    private func quick(_ app: Planner, _ t: Tracker) async throws -> QuickTracker {
        await app.readQuickLogs()
        return try #require(app.quickLogs?.first { $0.trackerId == t.id })
    }
    private func log(_ app: Planner, _ t: Tracker, _ value: String, day: String, field: String = "amount") throws {
        let at = try #require(day.planDate).at(minute: 540)
        try #require(app.send("logEntry", ["trackerId": t.id, "at": Int64(at.timeIntervalSince1970 * 1000), "values": [TrackValue(fieldId: field, value: value).payload]]))
    }
    private func day(_ app: Planner, _ t: Tracker, _ date: String) async throws -> TrackerDay {
        let month = String(date.prefix(7))
        await app.readTrackerMonth(t.id, month)
        return try #require(app.trackerMonth(t.id, month)?.days.first { $0.day == date })
    }

    /// "Done when" of phase 8.
    @Test func aGlassChangesTheRingTheEntryAndTheGoalTogether() async throws {
        let library = try TestLibrary(), app = library.app
        let water = try add(library, "water") { $0.repeatRule = RepeatRule(startDate: library.day(1), times: ["18:00"]); $0.alerts = [TaskReminder(anchor: "occurrence")] }
        try #require(app.saveGoal(GoalDraft(metric: "tracker", trackerId: water.id)))
        func ring() -> Double { app.state.tracking.stats(water.id)?.total ?? -1 }
        func goal() async throws -> Double { await app.readGoals(); return try #require(app.goals?.first).result.value }
        let first = try #require(try await quick(app, water).amounts.first)
        #expect(first == QuickAmount(value: "1", shown: 250))
        app.logQuick(water, .init(trackerId: water.id, value: first.value), said: nil)
        #expect(app.message?.text == "Water · 250 ml added" && app.message?.change != nil && app.logQuestion == nil)
        #expect(ring() == 1)
        #expect(try await goal() == 1)
        // The entry stands under its date.
        await app.readTrackerDay(water.id, library.day(0))
        let answer = try #require(app.trackerDay(water.id, library.day(0)))
        #expect(answer.entries.map(\.id) == app.state.tracking.logs(water.id).map(\.id) && answer.entries.count == 1)
        #expect(water.dayWords(answer.day) == ["Logged", "250 ml"])

        app.logQuick(water, .init(trackerId: water.id, amount: 500), said: nil)
        #expect(ring() == 3)
        #expect(try await goal() == 3)
        // Undo takes back all three.
        await app.undoMessage()
        #expect(ring() == 1 && app.state.tracking.logs(water.id).count == 1)
        #expect(try await goal() == 1)

        // Private and locked, nothing says what it is or how much was logged.
        library.unlock()
        var hidden = water
        hidden.isPrivate = true
        try #require(app.send("saveTracker", ["tracker": hidden.payload]))
        await app.readTrackerMonth(water.id, String(library.day(0).prefix(7)))
        library.lock()
        #expect(app.quickLogs == nil && app.trackerDay(water.id, library.day(0)) == nil && app.trackerMonth(water.id, String(library.day(0).prefix(7))) == nil)
        await app.readQuickLogs()
        #expect(app.quickLogs == [])
        await app.readTrackerMonth(water.id, String(library.day(0).prefix(7)))
        #expect(app.trackerMonth(water.id, String(library.day(0).prefix(7))) == nil)
        #expect(app.state.tracking.logs(water.id).isEmpty && app.state.tracking.item(water.id)?.name != "Water")
        #expect(!SearchRecord.publicItems(app.state).contains { $0.title.contains("Water") })
        let previous = SurfaceBridge.databasePath
        SurfaceBridge.databasePath = library.path
        defer { SurfaceBridge.databasePath = previous }
        #expect(try SurfaceBridge.tracker(id: water.id).0 == nil)
        let alerts = try JSONDecoder().decode(ReminderReport.self, from: Data(AlertScheduler(store: app.store).prepare(pendingJson: "[]", allowed: true).utf8))
        #expect(!alerts.add.isEmpty)
        for item in alerts.add { #expect(!(try item.request(timeSensitive: false).content.title.contains("Water"))) }
    }

    @Test func aPrivateTrackerAsksFirstAndAgainForARepeat() async throws {
        let library = try TestLibrary(), app = library.app
        library.unlock()
        let weight = try add(library, "weight")
        #expect(weight.isPrivate)
        app.logQuick(weight, .init(trackerId: weight.id, amount: 62), said: "62 kg")
        var question = try #require(app.logQuestion)
        #expect(question.title == "Weight · 62 kg" && question.message == "Log this to Weight?" && question.button == "Log")
        #expect(app.state.tracking.logs(weight.id).isEmpty && app.error == nil)
        app.logQuestion = nil
        question.act()
        // What was logged is on the page, never in the message.
        #expect(app.message?.text == "Entry logged" && app.state.tracking.logs(weight.id).count == 1)
        app.logQuick(weight, .init(trackerId: weight.id, amount: 62), said: "62 kg")
        question = try #require(app.logQuestion)
        #expect(question.message == "You logged the same a few minutes ago. Log it again?" && question.button == "Log again")
        #expect(app.state.tracking.logs(weight.id).count == 1)
        // The question names the tracker, so it goes when Private locks.
        library.lock()
        #expect(app.logQuestion == nil)
    }

    @Test func aRepeatedDoseIsNoticedAndACorrectionIsNot() throws {
        let library = try TestLibrary(), app = library.app
        let meds = try add(library, "medication") { t in
            t.name = "Vitamin D"; t.isPrivate = false
            t.fields = t.fields.map { var f = $0; if f.id == "dose" { f.defaultValue = "10" }; return f }
        }
        let now = Int64(app.now.timeIntervalSince1970 * 1000)
        let taken = [TrackValue(fieldId: "dose", value: "10"), TrackValue(fieldId: "taken", value: "true"), TrackValue(fieldId: "time", value: "09:00")]
        #expect(app.state.tracking.repeated(meds, taken, at: now, occurrence: nil) == nil)
        try #require(app.send("logEntry", ["trackerId": meds.id, "values": taken.map(\.payload)]))
        #expect(app.state.tracking.repeated(meds, taken, at: now, occurrence: nil) != nil)
        #expect(app.state.tracking.repeated(meds, [TrackValue(fieldId: "taken", value: "false")], at: now, occurrence: nil) == nil)
        #expect(app.state.tracking.repeated(meds, taken, at: now + 10 * 60_000, occurrence: nil) == nil)
        let entry = try #require(app.state.tracking.logs(meds.id).first)
        if let source = entry.sourceId { #expect(app.state.tracking.repeated(meds, taken, at: now, occurrence: source) == nil) }
        // Water is not asked about.
        let water = try add(library, "water"), glass = [TrackValue(fieldId: "amount", value: "1")]
        try #require(app.send("logEntry", ["trackerId": water.id, "values": glass.map(\.payload)]))
        #expect(app.state.tracking.repeated(water, glass, at: now, occurrence: nil) == nil)
        #expect(meds.oneTap == nil && water.oneTap?.id == "amount")
    }

    @Test func amountsAreWrittenTheWayPeopleSayThem() {
        #expect(amountText(250, "ml") == "250 ml")
        #expect(amountText(1000, "ml") == "1 L")
        #expect(amountText(1250, "ml") == "1.25 L")
        #expect(amountText(90, "min") == "1h 30m")
        #expect(amountText(2000, "") == "2,000")
        #expect(amountText(1, "cups") == "1 cup" && amountText(2, "cups") == "2 cups")
        #expect(amountText(1, "lbs") == "1 lbs")
        #expect(typedAmount(" 2,5 ") == 2.5)
        #expect(typedAmount("0") == nil && typedAmount("-1") == nil && typedAmount("") == nil && typedAmount("inf") == nil)
        #expect(TrackField(name: "Amount", type: "count", unit: "ml", displayUnit: "glasses").quickShown(500) == 500)
    }

    @Test func favouritesComeFirstAndAmountsGoBackToTheUsualOnes() async throws {
        let library = try TestLibrary(), app = library.app
        let water = try add(library, "water"), calm = try add(library, "meditation")
        await app.readQuickLogs()
        #expect(app.favouritesFirst(app.state.tracking.active).map(\.id) == [water.id, calm.id])
        #expect(app.choose(TrackerChoices(trackerId: calm.id, favorite: true), "Added to favourites"))
        #expect(app.message?.text == "Added to favourites")
        #expect(try await quick(app, calm).favorite)
        #expect(app.favouritesFirst(app.state.tracking.active).map(\.id) == [calm.id, water.id])
        #expect(app.choose(TrackerChoices(trackerId: calm.id, amounts: [40, 12]), "Quick amounts saved"))
        var now = try await quick(app, calm)
        #expect(now.amounts.map(\.shown) == [12, 40] && now.from == "chosen" && now.favorite)
        #expect(app.choose(TrackerChoices(trackerId: calm.id, amounts: []), "Usual amounts back"))
        now = try await quick(app, calm)
        #expect(now.from == "usual" && now.amounts.map(\.shown) == [5, 10, 20])
        await app.undoMessage()
        #expect(try await quick(app, calm).from == "chosen")
    }

    @Test func eachStateOfADayHasItsOwnWordsAndSign() async throws {
        let library = try TestLibrary(), app = library.app
        let water = try add(library, "water"), coffee = try add(library, "water") { $0.name = "Coffee"; $0.goal?.target = 2; $0.goal?.atMost = true }
        try log(app, water, "5", day: library.day(-5)); try log(app, water, "8", day: library.day(-4))
        try #require(app.send("excuseDays", ["start": library.day(-3), "end": library.day(-3), "trackerId": water.id]))
        try log(app, coffee, "3", day: library.day(-5))
        #expect(water.dayWords(try await day(app, water, library.day(-5))) == ["Goal missed", "1.25 L"])
        #expect(water.dayWords(try await day(app, water, library.day(-4))) == ["Goal met", "2 L"])
        #expect(water.dayWords(try await day(app, water, library.day(-3))) == ["Excused"])
        #expect(water.dayWords(try await day(app, water, library.day(-2))) == ["Nothing logged"])
        #expect(coffee.dayWords(try await day(app, coffee, library.day(-5))) == ["Over the goal", "750 ml"])
        #expect(Set(DayState.allCases.map(\.words)).count == 6 && Set(DayState.allCases.compactMap(\.icon)).count == 4)
        // A goal that counts entries, and a number without a unit.
        let run = try add(library, "fitness"), book = try add(library, "reading")
        #expect(run.dayWords(TrackerDay(day: "", state: "logged", entries: 1, amount: 1)) == ["Logged", "1 entry"])
        #expect(book.dayWords(TrackerDay(day: "", state: "met", entries: 2, amount: 20)) == ["Goal met", "20 pages"])
    }

    @Test func milestonesAreOffUntilChosenAndCountEveryDay() async throws {
        let library = try TestLibrary(), app = library.app
        let water = try add(library, "water")
        // Seven days with gaps between them.
        for n in [2, 3, 5, 8, 9, 12, 14] { try log(app, water, "1", day: library.day(-n)) }
        let month = String(library.day(0).prefix(7))
        await app.readTrackerMonth(water.id, month)
        #expect(app.trackerMonth(water.id, month)?.milestones == nil)
        #expect(app.choose(TrackerChoices(trackerId: water.id, milestones: true), "Milestones on"))
        await app.readTrackerMonth(water.id, month)
        let all = try #require(app.trackerMonth(water.id, month)?.milestones)
        #expect(all.days == 7 && all.next == 30 && all.reached.map(\.days) == [7] && all.reached.first?.on == library.day(-2))
    }
}
