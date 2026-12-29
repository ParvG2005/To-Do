import Foundation
import SwiftUI
import Testing
@testable import Daylight

/// Deep projects, prerequisites and the message about tasks that became ready.
@MainActor struct ProjectTests {
    /// Placement › Round › Topic › Set › Question, with a second step at each of the first levels.
    private func project(_ library: TestLibrary) throws -> [String] {
        var ids = [try library.task("Placement")]
        for title in ["Round", "Topic", "Set", "Question"] { ids.append(try library.task(title, ["parentId": ids.last!])) }
        ids.append(try library.task("Offer", ["parentId": ids[0]]))
        return ids
    }
    private func read(_ id: String, _ app: Planner) async throws -> ProjectView {
        await app.readProject(id)
        return try #require(app.project(id))
    }

    @Test func everyLevelStandsInPlaceAndAStepShowsTheWayBack() async throws {
        let library = try TestLibrary(), app = library.app
        let ids = try project(library)
        let all = try await read(ids[0], app)
        #expect(all.rows.map(\.id) == Array(ids[1...5]) && all.rows.map(\.depth) == [1, 2, 3, 4, 1])
        #expect(app.parents(ids[4]).map(\.title) == ["Placement", "Round", "Topic", "Set"])
        let branch = try await read(ids[2], app)
        #expect(branch.path.map(\.title) == ["Placement", "Round"] && branch.rows.map(\.id) == [ids[3], ids[4]])
    }

    /// A project can have hundreds of steps. Its page and that of its task draw the ones that show, however many there are.
    @Test func aLongProjectDrawsOnlyWhatShows() async throws {
        let library = try TestLibrary(), app = library.app
        func project(_ count: Int) async throws -> String {
            let root = try library.task("Project \(count)")
            for n in 0..<count { try library.task("Step \(n)", ["parentId": root]) }
            #expect(try await read(root, app).rows.count == count)
            return root
        }
        func seconds(_ page: some View) -> Double {
            let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 400, height: 800))
            window.rootViewController = UIHostingController(rootView: page.environment(app))
            let clock = ContinuousClock()
            let took = clock.measure { window.isHidden = false; window.layoutIfNeeded(); RunLoop.main.run(until: .now) }
            window.isHidden = true
            return Double(took.components.seconds) + Double(took.components.attoseconds) / 1e18
        }
        let few = try await project(20), many = try await project(300)
        _ = (seconds(ProjectScreen(id: few)), seconds(DetailScreen(id: few)))
        let steps = (seconds(ProjectScreen(id: few)), seconds(ProjectScreen(id: many))), task = (seconds(DetailScreen(id: few)), seconds(DetailScreen(id: many)))
        #expect(steps.1 < max(steps.0, 0.05) * 3, "The project: 20 steps took \(steps.0) s and 300 took \(steps.1) s")
        #expect(task.1 < max(task.0, 0.05) * 3, "The task: 20 steps took \(task.0) s and 300 took \(task.1) s")
    }

    @Test func foldedBranchesAndFinishedStepsAreKeptForTheNextVisit() async throws {
        let library = try TestLibrary(), app = library.app
        let ids = try project(library)
        let place = app.place(ids[0])
        let rows = try await read(ids[0], app).rows
        #expect(place.shown(rows).count == 5 && place.folds(rows) == [ids[1], ids[2], ids[3]])
        place.folded = [ids[2]]
        #expect(place.shown(rows).map(\.id) == [ids[1], ids[2], ids[5]])
        #expect(app.place(ids[0]).folded == [ids[2]], "The same view of it opens again")
        try library.done(ids[5])
        place.hide = true
        let less = try await read(ids[0], app)
        #expect(less.hidden == 1 && !less.rows.contains { $0.id == ids[5] })
    }

    @Test func stepsMoveBesideIntoAndOut() async throws {
        let library = try TestLibrary(), app = library.app
        let ids = try project(library)
        #expect(app.places(ids[5], beside: [ids[1], ids[5]]).map(\.title) == ["Move up", "Move into “Round”", "Move out of “Placement”"])
        #expect(app.places(ids[1], beside: [ids[1], ids[5]]).map(\.title) == ["Move down", "Move out of “Placement”"])
        #expect(app.places(ids[0], beside: [ids[0]]).isEmpty)
        app.places(ids[5], beside: [ids[1], ids[5]])[0].run()
        #expect(app.message?.text == "Step moved")
        #expect(try await read(ids[0], app).rows.first?.id == ids[5])
        app.moveStep(ids[5], "into", ids[4])
        #expect(app.state.item(ids[5])?.parentId == ids[4])
        app.moveStep(ids[5], "out")
        #expect(app.state.item(ids[5])?.parentId == ids[3])
        app.moveStep(ids[5], "after", ids[1])
        #expect(app.state.item(ids[5])?.parentId == ids[0])
        await app.undoMessage()
        #expect(app.state.item(ids[5])?.parentId == ids[3])
    }

    @Test func twoQuickMovesOfAStepBothCount() throws {
        let library = try TestLibrary(), app = library.app
        let project = try library.task("Placement"), steps = try ["One", "Two", "Three"].map { try library.task($0, ["parentId": project]) }
        func twice(_ id: String, _ title: String) throws {
            let action = try #require(app.places(id, beside: app.state.children(project).map(\.id)).first { $0.title == title })
            action.run(); action.run()
        }
        try twice(steps[2], "Move up")
        #expect(app.state.children(project).map(\.id) == [steps[2], steps[0], steps[1]])
        try twice(steps[2], "Move down")
        #expect(app.state.children(project).map(\.id) == steps)
    }

    /// What a drop on a row means: the middle goes inside, an edge lands beside, and never on a step of its own.
    @Test func aDropLandsBesideOrInside() async throws {
        let library = try TestLibrary(), app = library.app
        let ids = try project(library)
        let rows = try await read(ids[0], app).rows
        #expect(StepAim.at(4, height: 56, dragged: ids[5], on: ids[1], rows) == StepAim(on: ids[1], where: "before"))
        #expect(StepAim.at(28, height: 56, dragged: ids[5], on: ids[1], rows) == StepAim(on: ids[1], where: "into"))
        #expect(StepAim.at(52, height: 56, dragged: ids[5], on: ids[4], rows) == StepAim(on: ids[4], where: "after"))
        // Below an open branch the first place is inside it.
        #expect(StepAim.at(52, height: 56, dragged: ids[5], on: ids[1], rows) == StepAim(on: ids[2], where: "before"))
        #expect(StepAim.at(28, height: 56, dragged: ids[1], on: ids[3], rows) == nil)
        #expect(StepAim.at(28, height: 56, dragged: ids[1], on: ids[1], rows) == nil)
    }

    @Test func thePrerequisiteComesBeforeCompletingAnyway() throws {
        let library = try TestLibrary(), app = library.app
        let first = try library.task("Buy paint"), second = try library.task("Paint wall")
        try #require(app.send("addDependency", ["from": first, "to": second]))
        app.toggle([second], complete: true)
        let action = try #require(app.blockedAction)
        app.work(on: try #require(action.blocker(app.state)?.id))
        #expect(app.blockedAction == nil)
        guard case .schedule(let ids) = app.modal else { Issue.record("Work on it did not open"); return }
        #expect(ids == [first] && app.state.item(second)?.done == false)
        app.modal = nil
        // A locked Private one can't be opened, so only the plain choices stay.
        library.unlock()
        let secret = try library.list("Journal", isPrivate: true)
        try #require(app.send("moveTasks", ["ids": [first], "listId": secret]))
        library.lock()
        app.toggle([second], complete: true)
        #expect(try #require(app.blockedAction).blocker(app.state) == nil)
    }

    @Test func whatBecameReadyIsOneTapAway() throws {
        let library = try TestLibrary(), app = library.app
        let first = try library.task("Buy paint"), second = try library.task("Paint wall"), third = try library.task("Paint door")
        try #require(app.send("addDependency", ["from": first, "to": second]))
        app.toggle([first], complete: true)
        #expect(app.message?.text == "“Paint wall” is ready" && app.message?.open == Planner.Opening(label: "Open", page: .item(second)))
        app.follow(try #require(app.message?.open))
        #expect(app.path == [.item(second)] && app.message == nil)
        app.path = []
        app.toggle([first], complete: false)
        try #require(app.send("addDependency", ["from": first, "to": third]))
        app.toggle([first], complete: true)
        #expect(app.message?.text == "2 tasks are ready")
        guard case .ready(let ids) = app.message?.open?.page else { Issue.record("Expected the list of them"); return }
        #expect(app.message?.open?.label == "Show" && Set(ids) == [second, third])
    }

    @Test func aProjectOfPrivateClosesWhenItLocks() async throws {
        let library = try TestLibrary(), app = library.app
        library.unlock()
        let secret = try library.list("Journal", isPrivate: true)
        let id = try library.task("Therapy", ["listId": secret])
        try library.task("Write", ["listId": secret, "parentId": id])
        app.path = [.project(id)]
        await app.readProject(id)
        #expect(app.project(id)?.rows.count == 1)
        app.place(id).folded = ["x"]
        library.lock()
        #expect(app.path.isEmpty && app.project(id) == nil)
        #expect(app.place(id).folded == ["x"], "Only an id, for when it opens again")
    }
}
