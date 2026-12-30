import Foundation
import Testing
@testable import Daylight

/// Search over everything, Smart Lists and the length of a task.
@MainActor struct SearchTests {
    private func find(_ filter: SearchFilter, _ app: Planner) async throws -> SearchResults {
        let desk = SearchDesk()
        await desk.find(filter, app)
        return try #require(desk.results(app))
    }
    private func titles(_ hits: [SearchHit], _ app: Planner) -> [String] { hits.compactMap { app.state.item($0.id)?.title } }

    @Test func oneBoxFindsEveryKindWithTheWayToEachTask() async throws {
        let library = try TestLibrary(), app = library.app
        let list = try library.list("Placement mock")
        let project = try library.task("Prepare for interviews", ["listId": list])
        let step = try library.task("Company round", ["listId": list, "parentId": project])
        let deep = try library.task("Mock test 1", ["listId": list, "parentId": step, "tags": ["mock-tests"]])
        try library.task("Buy milk", ["notes": "Mocktail party on Friday"])
        let found = try await find(SearchFilter(query: "mock"), app)
        #expect(titles(found.tasks, app) == ["Mock test 1", "Buy milk"])
        #expect(found.tasks[0].parents == [project, step])
        #expect(app.way(found.tasks[0]) == "Placement mock › Prepare for interviews › Company round")
        #expect(found.lists == [list] && found.tags == ["mock-tests"])
        #expect(found.tasks[0].id == deep)
        // The part of the notes that was found stands under the title.
        #expect(excerpt("Bring cups.\nMocktail party on Friday", ["mocktail"]) == "Bring cups. Mocktail party on Friday")
        #expect(excerpt(String(repeating: "word ", count: 20) + "Mocktail party", ["mocktail"])?.hasPrefix("…word") == true)
        #expect(excerpt("Nothing here", ["mocktail"]) == nil)
    }

    @Test func theEmptyBoxShowsWhatWasOpenedLastAndNothingPrivate() async throws {
        let library = try TestLibrary(), app = library.app
        let open = try library.task("Resume draft")
        library.unlock()
        let secret = try library.list("Journal", isPrivate: true)
        let hidden = try library.task("Therapy notes", ["listId": secret])
        #expect(await app.readRecent().isEmpty)
        await app.remember("task", open, "resume")
        await app.remember("task", hidden, "therapy")
        await app.remember("list", secret, "jour")
        #expect(await app.readRecent().map(\.name) == ["Resume draft"])
        app.forgetRecent()
        #expect(await app.readRecent().isEmpty)
    }

    @Test func freeTimeKeepsUnknownLengthsApartAndALengthCanBeSet() async throws {
        let library = try TestLibrary(), app = library.app
        let short = try library.task("Read two pages"), long = try library.task("Write the report"), other = try library.task("Tidy the desk")
        #expect(app.setLength(short, 20) && app.message?.text == "Length set to 20m")
        #expect(app.setLength(long, 90))
        #expect(app.state.item(short)?.estimateMin == 20)
        var found = try await find(SearchFilter(minutes: 30), app)
        #expect(titles(found.tasks, app) == ["Read two pages"] && titles(found.unestimated, app) == ["Tidy the desk"])
        #expect(app.setLength(other, 30))
        found = try await find(SearchFilter(minutes: 30), app)
        #expect(Set(titles(found.tasks, app)) == ["Read two pages", "Tidy the desk"] && found.unestimated.isEmpty)
        #expect(app.setLength(other, nil) && app.message?.text == "Length removed" && app.state.item(other)?.estimateMin == nil)
        #expect(minutesTyped("45") == 45 && minutesTyped("0") == nil && minutesTyped("1441") == nil && minutesTyped("") == nil && minutesTyped("ten") == nil)
    }

    @Test func aFilterReadsAsOneLine() throws {
        let library = try TestLibrary(), app = library.app
        let list = try library.list("Placement")
        #expect(app.words(SearchFilter(query: " mock ", listId: list, tag: "practice", priority: "high", status: "open", days: 7))
            == "“mock” · Open · Placement · #practice · Next 7 days · High priority")
        #expect(app.words(SearchFilter(listId: SearchFilter.inbox, priority: "none", minutes: 90)) == "Inbox · No priority · 1h 30m available")
        #expect(app.words(SearchFilter(days: 1, estimated: false)) == "Today · No length yet")
        #expect(app.words(SearchFilter(start: "2026-12-01", end: "2026-12-06", estimated: true)) == "1 Dec – 6 Dec · Length is set")
        #expect(app.words(SearchFilter(start: "2026-12-01")) == "From 1 Dec")
        #expect(SearchFilter(query: "  ").isEmpty && !SearchFilter(status: "open").isEmpty)
    }

    @Test func aBulkEditFromResultsIsOneUndo() async throws {
        let library = try TestLibrary(), app = library.app
        let ids = [try library.task("Mock one"), try library.task("Mock two"), try library.task("Mock three")]
        app.selecting = true
        app.selected = Set(ids)
        #expect(app.setPriority(ids, "high"))
        #expect(app.message?.text == "3 tasks changed" && !app.selecting)
        #expect(ids.allSatisfy { app.state.item($0)?.priority == "high" })
        await app.undoMessage()
        #expect(ids.allSatisfy { app.state.item($0)?.priority == "none" })
        #expect(app.setPriority([ids[0]], "low") && app.message?.text == "1 task changed")
    }

    @Test func smartListsAreSavedPinnedMovedRenamedAndDeleted() async throws {
        let library = try TestLibrary(), app = library.app
        try library.task("Mock one", ["priority": "high"])
        #expect(app.saveSmart("High priority", SearchFilter(priority: "high")) && app.message?.text == "Smart List saved")
        #expect(app.saveSmart("Short", SearchFilter(minutes: 30)))
        #expect(app.saveSmart("Mock", SearchFilter(query: "mock")))
        await app.readSmartLists()
        var all = try #require(app.smartLists)
        #expect(all.map(\.name) == ["High priority", "Short", "Mock"] && all.map(\.count) == [1, 0, 1])
        #expect(all[1].filter == SearchFilter(minutes: 30))
        app.pin(all[2])
        #expect(app.message?.text == "Smart List pinned")
        await app.readSmartLists()
        all = try #require(app.smartLists)
        #expect(all.map(\.name) == ["Mock", "High priority", "Short"], "Pinned ones come first")
        // It moves among those it stands with, never past the pinned ones.
        app.moveSmart(all[1].id, to: 0)
        #expect(app.message?.text == "Smart List pinned", "Nothing changed")
        app.moveSmart(all[2].id, to: 1)
        #expect(app.message?.text == "Smart Lists reordered")
        await app.readSmartLists()
        all = try #require(app.smartLists)
        #expect(all.map(\.name) == ["Mock", "Short", "High priority"])
        #expect(app.rename(all[0], to: "Mock tests") && app.changeFilter(all[0].id, SearchFilter(query: "mock", status: "open")))
        #expect(app.message?.text == "Filter changed")
        #expect(app.deleteSmart(all[1].id))
        await app.readSmartLists()
        all = try #require(app.smartLists)
        #expect(all.map(\.name) == ["Mock tests", "High priority"] && all[0].filter.status == "open")
        await app.undoMessage()
        await app.readSmartLists()
        #expect(app.smartLists?.count == 3)
    }

    @Test func nothingOfPrivateStaysAfterARelock() async throws {
        let library = try TestLibrary(), app = library.app
        library.unlock()
        let secret = try library.list("Journal", isPrivate: true)
        let hidden = try library.task("Therapy mock", ["listId": secret])
        #expect(app.saveSmart("Journal work", SearchFilter(listId: secret)))
        await app.readSmartLists()
        #expect(app.smartLists?.count == 1)
        let desk = SearchDesk()
        await desk.find(SearchFilter(query: "therapy"), app)
        #expect(desk.results(app)?.tasks.map(\.id) == [hidden])
        app.path = [.search]
        library.lock()
        #expect(desk.results(app) == nil, "An answer read with Private open is never shown once it is locked")
        #expect(app.smartLists == nil && app.path.isEmpty)
        await desk.find(SearchFilter(query: "therapy"), app)
        #expect(desk.results(app)?.tasks.isEmpty == true)
        await app.readSmartLists()
        #expect(app.smartLists?.isEmpty == true)
    }

    @Test func anOldAnswerNeverReplacesANewerOne() async throws {
        let library = try TestLibrary(), app = library.app
        try library.task("Project", ["steps": (1...300).map { "Mock test \($0)" }])
        let desk = SearchDesk()
        async let first: Void = desk.find(SearchFilter(query: "mock"), app)
        async let second: Void = desk.find(SearchFilter(query: "mock test 300"), app)
        _ = await (first, second)
        #expect(desk.answer?.filter.query == "mock test 300")
        #expect(desk.results(app)?.tasks.count == 1)
    }

    @Test func fiveThousandTasksAreSearchedWhileTheMainThreadStaysFree() async throws {
        let library = try TestLibrary(), app = library.app
        let steps = (1...499).map { "Mock step \($0)" }
        for n in 1...10 { try library.task("Project \(n)", ["steps": steps]) }
        try #require(app.state.tasks.count == 5000)
        let desk = SearchDesk()
        let work = Task { await desk.find(SearchFilter(query: "mock step 49"), app) }
        // The longest the main thread went without a turn while the search ran.
        let began = ContinuousClock.now
        var worst = Duration.zero, last = began
        while desk.answer == nil {
            await Task.yield()
            worst = max(worst, ContinuousClock.now - last)
            last = .now
        }
        let whole = ContinuousClock.now - began
        await work.value
        #expect(desk.results(app)?.tasks.count == 150, "49, 149 … 449 and 490 to 499, in ten projects")
        // A search on the main thread would hold it the whole time. A fixed limit would measure the computer.
        #expect(worst < whole / 2, "The main thread waited \(worst) of \(whole)")
    }

    /// The search field reads the filter from the desk, so it never waits for an answer.
    @Test func resultsKeepTheLastAnswerUntilTheNextOne() async throws {
        let library = try TestLibrary(), app = library.app
        try library.task("Mock one")
        let desk = SearchDesk()
        await desk.find(SearchFilter(query: "mock"), app)
        desk.filter.query = "mock o"
        #expect(desk.results(app)?.tasks.count == 1)
        await desk.find(SearchFilter(), app)
        #expect(desk.results(app) == nil)
    }
}
