import AppIntents
import Foundation
import Testing
@testable import Daylight

@Suite(.serialized)
@MainActor
struct SurfaceBridgeTests {
    /// The widget must use a second locked connection, even while the user has unlocked the host app.
    private func withStore(_ run: (Planner) async throws -> Void) async throws {
        let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let path = folder.appending(path: "Daylight.sqlite").path
        let model = Planner(path: path)
        let previousPath = SurfaceBridge.databasePath
        let previousHandler = SurfaceBridge.didMutate
        SurfaceBridge.databasePath = path
        SurfaceBridge.didMutate = { model.reload() }
        defer {
            SurfaceBridge.databasePath = previousPath
            SurfaceBridge.didMutate = previousHandler
        }
        try await run(model)
    }

    @Test func privateAndArchivedItemsNeverResolveThroughQueriesOrWidgets() async throws {
        try await withStore { model in
            model.store.setUnlocked(unlocked: true)
            try #require(model.send("createList", ["name": "Personal", "isPrivate": true]))
            let hidden = try #require(model.state.folders.first)
            let day = Dates.day(model.now)
            try #require(model.send("createTask", ["title": "Unlisted appointment", "listId": hidden.id, "deadline": ["date": day]]))
            let privateTask = try #require(model.state.visible.first)
            try #require(model.send("createList", ["name": "Old work"]))
            let archive = try #require(model.state.folders.first { $0.id != hidden.id })
            try #require(model.send("createTask", ["title": "Archived project", "listId": archive.id, "deadline": ["date": day]]))
            try #require(model.send("editList", ["id": archive.id, "archived": true]))
            try await SurfaceBridge.add(title: "Call office", list: nil, deadline: model.now, allDay: true)
            let queries = DaylightTaskQuery()
            let named = try await queries.entities(matching: "Unlisted")
            let direct = try await queries.entities(for: [privateTask.id])
            let suggestions = try await queries.suggestedEntities()
            let lists = try await DaylightListQuery().entities(for: [hidden.id, archive.id])
            #expect(named.isEmpty && direct.isEmpty && lists.isEmpty)
            #expect(suggestions.map(\.name) == ["Call office"])
            let today = try SurfaceBridge.today(at: model.now)
            #expect(today.items.map(\.title) == ["Call office"])
            #expect(today.privateCount == 1)
            #expect(today.remaining == 1)
            do {
                try await SurfaceBridge.complete(id: privateTask.id)
                Issue.record("A saved shortcut completed a private task.")
            } catch SurfaceError.missing {}
            #expect(model.state.item(privateTask.id)?.done == false)
        }
    }

    @Test func widgetOpensATaskThatWaitsAndCompletesItOnceNothingIsInTheWay() async throws {
        try await withStore { model in
            try #require(model.send("createTask", ["title": "Collect documents"]))
            let prerequisite = try #require(model.state.visible.first)
            try #require(model.send("createTask", ["title": "Submit claim", "deadline": ["date": Dates.day(model.now)],
                                                  "steps": ["Scan", "Send"]]))
            let group = try #require(model.state.visible.first { $0.title == "Submit claim" })
            try #require(model.send("addDependency", ["from": prerequisite.id, "to": group.id]))
            let item = try #require(SurfaceBridge.today(at: model.now).items.first)
            #expect(item.waiting)
            var opened: URL?
            let previous = SurfaceBridge.open
            SurfaceBridge.open = { opened = $0 }
            defer { SurfaceBridge.open = previous }
            _ = try await CompleteWidgetItem(item: item).perform()
            #expect(opened?.absoluteString == "daylight://task/" + group.id)
            #expect(model.state.item(group.id)?.done == false)
            let shortcut = CompleteDaylightTask()
            shortcut.task = DaylightTaskEntity(id: group.id, name: group.title)
            do {
                _ = try await shortcut.perform()
                Issue.record("A shortcut completed a task that waits on another.")
            } catch let error as SurfaceError {
                #expect(error.errorDescription == "“Submit claim” still waits on “Collect documents”.")
            }
            #expect(model.state.item(group.id)?.done == false)

            try await SurfaceBridge.complete(id: prerequisite.id)
            let ready = try #require(SurfaceBridge.today(at: model.now).items.first)
            #expect(!ready.waiting)
            _ = try await CompleteWidgetItem(item: ready).perform()
            #expect(model.state.item(group.id)?.done == true)
            #expect(model.state.children(group.id).allSatisfy { $0.done })
            let progress = try SurfaceBridge.today(at: model.now)
            // Both were added today, so they are finished but were never part of what was planned for the day.
            #expect(progress.remaining == 0 && progress.completed == 0 && progress.total == 0)
            try #require(model.send("undo"))
            #expect(model.state.item(group.id)?.done == false)
            #expect(model.state.children(group.id).allSatisfy { !$0.done })
        }
    }

    @Test func waterWidgetTracksTheGoalThenRejectsAStalePrivateSelection() async throws {
        try await withStore { model in
            let water = try #require(model.state.tracking.starters.first { $0.starterKind == "water" })
            let sleep = try #require(model.state.tracking.starters.first { $0.starterKind == "sleep" })
            try #require(model.send("saveTracker", ["tracker": water.payload]))
            try #require(model.send("saveTracker", ["tracker": sleep.payload]))
            var tracker = try #require(model.state.tracking.active.first { $0.starterKind == "water" })
            let quick = try await QuickLogQuery().suggestedEntities()
            #expect(quick.map(\.id) == [tracker.id])
            let choices = try await DaylightTrackerQuery().suggestedEntities()
            #expect(choices.count == 2)
            try await SurfaceBridge.log(id: tracker.id, amount: 7)
            let widget = LogWidgetTracker(id: tracker.id)
            _ = try await widget.perform()
            let ring = try #require(SurfaceBridge.tracker(id: tracker.id).0)
            #expect(ring.fraction == 1)
            #expect(model.state.tracking.stats(tracker.id)?.total == 8)
            model.store.setUnlocked(unlocked: true)
            tracker.isPrivate = true
            try #require(model.send("saveTracker", ["tracker": tracker.payload]))
            let hidden = try SurfaceBridge.tracker(id: tracker.id)
            #expect(hidden.0 == nil)
            let saved = try await DaylightTrackerQuery().entities(for: [tracker.id])
            let matches = try await QuickLogQuery().entities(matching: "Water")
            #expect(saved.isEmpty && matches.isEmpty)
            do {
                _ = try await widget.perform()
                Issue.record("A stale widget logged a private tracker.")
            } catch SurfaceError.missing {}
            #expect(model.state.tracking.stats(tracker.id)?.total == 8)
        }
    }

    @Test func addIntentUsesNaturalLanguageAndCompletesTheDisplayedOccurrenceOnly() async throws {
        try await withStore { model in
            let intent = AddDaylightTask()
            intent.taskTitle = "Water plants today 11:55pm every day"
            intent.list = nil
            intent.deadline = nil
            intent.allDay = false
            _ = try await intent.perform()
            let task = try #require(model.state.visible.first)
            #expect(task.title == "Water plants")
            #expect(task.repeatRule?.frequency == "daily")
            let today = try SurfaceBridge.today(at: model.now)
            let event = try #require(today.items.first)
            #expect(event.occurrenceID != nil)
            _ = try await CompleteWidgetItem(item: event).perform()
            let report = model.report(model.now, model.now.daysLater(1))
            #expect(report.days.first?.events.first?.done == true)
            #expect(report.days.last?.events.first?.done == false)
        }
    }
}
