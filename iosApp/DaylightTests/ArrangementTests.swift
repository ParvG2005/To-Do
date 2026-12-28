import Foundation
import SwiftUI
import Testing
@testable import Daylight

/// What Settings › Preferences saves, and what follows from it.
@MainActor @Suite(.serialized) struct ArrangementTests {
    @Test func everyDefaultIsWhatTheAppDidBefore() throws {
        let library = try TestLibrary(), app = library.app
        #expect(app.prefs == AppPreferences())
        #expect(app.prefs.sections.map(\.id) == AppPreferences.usualSections && Set(AppPreferences.sectionNames.keys) == Set(AppPreferences.usualSections))
        #expect(app.prefs.swipeHint == "Swipe right to file · Left to schedule")
        #expect(app.prefs.awake == nil && !app.compact)
        app.openChosenTab()
        #expect(app.tab == .today)
    }

    @Test func theOpeningTabIsForAnOrdinaryStartOnly() async throws {
        let library = try TestLibrary(), app = library.app
        let essay = try library.task("Essay")
        #expect(app.prefer("Opening tab saved", ["openingTab": "plan"]))
        #expect(app.message?.text == "Opening tab saved")
        // Another start of the app.
        let next = Planner(path: library.path)
        next.openChosenTab()
        #expect(next.tab == .plan && next.path.isEmpty)
        next.openSurface(try #require(URL(string: "daylight://task/" + essay)))
        #expect(next.path == [.item(essay)])
        next.openSurface(try #require(URL(string: "daylight://today")))
        #expect(next.tab == .today && next.path.isEmpty)
        await app.undoMessage()
        #expect(app.prefs.openingTab == "today")
    }

    /// Thousands of tasks without a day once held up the whole page, because every row was drawn at once.
    @Test func aLongUnscheduledListDrawsOnlyWhatShows() throws {
        let app = try TestLibrary().app
        func seconds(_ count: Int) throws -> Double {
            let tasks: [[String: Any]] = (0..<count).map { n in
                ["id": "t\(n)", "title": "Task \(n)", "notes": "", "priority": "none", "links": [String](), "tags": [String](), "order": n, "total": 0, "completed": 0,
                 "done": false, "trashRoot": false, "history": [String](), "blocks": [String](), "blockedBy": [String](), "reopenedPrerequisite": false, "warning": false,
                 "missed": 0, "alerts": [String](), "readyToStart": false]
            }
            app.state.tasks = try JSONDecoder().decode([Item].self, from: JSONSerialization.data(withJSONObject: tasks))
            let page = ScrollView { VStack { UnscheduledTray(ids: app.state.tasks.map(\.id), today: true) } }.environment(app)
            let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 400, height: 800))
            window.rootViewController = UIHostingController(rootView: page)
            let clock = ContinuousClock()
            let took = clock.measure { window.isHidden = false; window.layoutIfNeeded(); RunLoop.main.run(until: .now) }
            window.isHidden = true
            return Double(took.components.seconds) + Double(took.components.attoseconds) / 1e18
        }
        _ = try seconds(40)
        let short = try seconds(40), long = try seconds(1200)
        #expect(long < max(short, 0.05) * 8, "40 tasks took \(short) s and 1200 took \(long) s")
    }

    @Test func theOrderOfTodayIsKeptAndGoesBack() async throws {
        let library = try TestLibrary(), app = library.app
        let order = ["unscheduled", "timeline", "next", "routine", "overdue", "missed", "allDay"]
        #expect(app.prefer("Order of Today saved", ["sections": order]))
        #expect(app.prefs.sections.map(\.id) == order)
        #expect(Planner(path: library.path).prefs.sections.map(\.id) == order)
        #expect(app.prefer("Usual order of Today", ["sections": NSNull()]))
        #expect(app.prefs.sections.map(\.id) == AppPreferences.usualSections)
        await app.undoMessage()
        #expect(app.prefs.sections.map(\.id) == order)
    }

    @Test func aFoldIsKeptOnThisPhoneAndAnOlderOneStays() throws {
        let library = try TestLibrary(), app = library.app, old = UserDefaults.standard
        let keys = Planner.oldFolds.values, before = keys.map { ($0, old.object(forKey: $0)) }
        defer { for (key, value) in before { old.set(value, forKey: key) } }
        keys.forEach { old.removeObject(forKey: $0) }
        #expect(app.folded("overdue") == nil && app.folded("timeline") == nil)
        old.set(2, forKey: "today.overdue.expanded"); old.set(1, forKey: "today.missed.expanded")
        #expect(app.folded("overdue") == true && app.folded("missed") == false)
        app.fold("overdue", false)
        #expect(app.folded("overdue") == false && old.object(forKey: "today.overdue.expanded") == nil)
        app.fold("overdue", nil)
        #expect(app.folded("overdue") == nil)
        app.fold("timeline", true)
        #expect(app.folded("timeline") == true && Planner(path: library.path).folded("timeline") == true)
        #expect(app.message == nil && app.error == nil, "Folding says nothing and has no Undo")
    }

    @Test func theOldRoutineSettingMovesOnce() throws {
        let library = try TestLibrary(), app = library.app
        let old = try #require(UserDefaults(suiteName: "ArrangementTests"))
        old.removePersistentDomain(forName: "ArrangementTests")
        defer { old.removePersistentDomain(forName: "ArrangementTests") }
        app.adoptOldRoutines(old)
        #expect(app.prefs.weekday == .init() && app.prefs.weekend == .init())
        old.set(true, forKey: Routine.morning); old.set(false, forKey: Routine.evening)
        app.adoptOldRoutines(old)
        #expect(app.prefs.weekday == .init(morning: true) && app.prefs.weekend == .init(morning: true) && app.prefs.today.morning)
        #expect(old.object(forKey: Routine.morning) == nil && old.object(forKey: Routine.evening) == nil)
        // Turned off later, it stays off.
        app.setRoutine(\.morning, false)
        app.adoptOldRoutines(old)
        #expect(app.prefs.weekday == .init() && app.prefs.weekend == .init())
    }

    @Test func routinesAreForWeekdaysAndWeekendsApart() throws {
        let library = try TestLibrary(), app = library.app
        app.setRoutine(\.morning, true, days: ["weekend"])
        #expect(app.message?.text == "Weekend routine saved")
        #expect(app.prefs.weekend.morning && !app.prefs.weekday.morning)
        let weekend = Calendar(identifier: .gregorian).isDateInWeekend(app.now)
        #expect(app.prefs.today.morning == weekend)
        app.setRoutine(\.evening, true)
        #expect(app.prefs.weekday == .init(evening: true) && app.prefs.weekend == .init(morning: true, evening: true))
    }

    @Test func theTimelineCoversTheHoursUp() throws {
        let library = try TestLibrary(), app = library.app, day = "2026-12-15"
        func hours(_ sleep: String, _ up: String, at now: String = "10:00") throws -> [Int] {
            try #require(app.prefer(nil, ["sleepHours": ["start": sleep, "end": up]]))
            let at = try #require(day.planDate).at(minute: Int(now.prefix(2))! * 60 + Int(now.suffix(2))!)
            let all = Timeline.hours([], on: day, now: at, awake: app.prefs.awake)
            return [all.start, all.end]
        }
        #expect(try hours("23:00", "07:00") == [7, 23])
        #expect(try hours("22:30", "06:45") == [6, 23])
        #expect(try hours("01:00", "09:30") == [9, 24], "To bed after midnight")
        #expect(try hours("08:00", "16:00", at: "17:00") == [16, 24], "Sleeping by day")
        #expect(try hours("23:00", "07:00", at: "05:20") == [5, 23], "Up early: the hour it is now is there")
        #expect(try hours("22:00", "07:00", at: "23:10") == [7, 24])
        let noon = try #require(day.planDate).at(minute: 720)
        #expect(Timeline.hours([], on: day, now: noon) == (8, 18))
        #expect(Timeline.nowLine([], on: day, now: try #require(day.planDate).at(minute: 20 * 60), awake: (7, 23)) == 20 * 60)
        #expect(app.prefer("Sleeping hours off", ["sleepHours": NSNull()]) && app.prefs.awake == nil)
        // The same time twice is refused, and nothing changes.
        #expect(!app.prefer(nil, ["sleepHours": ["start": "07:00", "end": "07:00"]]) && app.prefs.sleepHours == nil)
    }

    @Test func eachSwipeDoesWhatItSaysAndTheHintFollows() async throws {
        let library = try TestLibrary(), app = library.app
        let id = try library.task("Essay")
        func item() -> Item? { app.state.roots(nil).first { $0.id == id } }
        #expect(app.prefer("Swipe right saved", ["swipeRight": "delete"]) && app.prefer("Swipe left saved", ["swipeLeft": "complete"]))
        #expect(app.prefs.right == .delete && app.prefs.left == .complete && app.prefs.swipeHint == "Swipe right to delete · Left to complete")
        app.swipe(.complete, try #require(item()))
        #expect(item()?.done == true)
        app.swipe(.complete, try #require(item()))
        #expect(item()?.done == false)
        app.swipe(.file, try #require(item()))
        #expect(app.modal?.id == Modal.move([id]).id)
        app.modal = nil
        app.swipe(.schedule, try #require(item()))
        #expect(app.modal?.id == Modal.schedule([id]).id)
        app.modal = nil
        app.swipe(.delete, try #require(item()))
        #expect(item() == nil && app.message?.change != nil)
        await app.undoMessage()
        #expect(item() != nil)
        #expect(app.prefer(nil, ["swipeRight": "none"]) && app.prefs.swipeHint == "Swipe left to complete")
        #expect(app.prefer(nil, ["swipeLeft": "none"]) && app.prefs.swipeHint == nil)
    }
}
