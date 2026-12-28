import Foundation
import Testing
import UIKit
@testable import Daylight

/// The template library, the preview and what a template adds, over a real library.
@MainActor
struct TemplatesTests {
    private let placement = "placement-preparation"
    private func planner() throws -> Planner {
        let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return Planner(path: folder.appending(path: "Daylight.sqlite").path)
    }
    private func day(_ app: Planner, _ n: Int) -> String { Dates.day(app.now.daysLater(n)) }
    private func entry(_ app: Planner, _ id: String) async throws -> TemplateEntry {
        try #require(await app.shelf()?.templates.first { $0.id == id })
    }
    private func mine(_ app: Planner) async -> [TemplateEntry] { await app.shelf()?.templates.filter { !$0.builtIn } ?? [] }
    private func row(_ view: TemplateView, _ title: String) throws -> TemplateRow {
        try #require(view.rows.first { $0.step.title.hasPrefix(title) }, "No step \(title)")
    }
    private func add(_ app: Planner, _ title: String, _ fields: [String: Any] = [:]) throws -> String {
        try #require(app.send("createTask", fields.merging(["title": title]) { a, _ in a }))
        return try #require(app.state.visible.last { $0.title == title && $0.parentId == nil }).id
    }
    private func list(_ app: Planner, _ name: String, isPrivate: Bool = false) throws -> String {
        try #require(app.send("createList", ["name": name, "isPrivate": isPrivate]))
        return try #require(app.state.folders.last { $0.name == name }).id
    }
    private func unlock(_ app: Planner) { app.store.setUnlocked(unlocked: true); app.reload() }
    private func roots(_ app: Planner, _ title: String) -> [Item] { app.state.visible.filter { $0.title == title && $0.parentId == nil } }

    // MARK: The library

    @Test func everyIconOfTheLibraryHasASymbol() async throws {
        let app = try planner()
        #expect(app.taskToTemplate(try add(app, "Trip")))
        let shelf = try #require(await app.shelf())
        let names = shelf.categories.map(\.icon) + shelf.templates.map(\.icon)
        #expect(shelf.templates.count == 41 && shelf.categories.count == 13)
        #expect(Set(names).filter { UIImage(systemName: $0) == nil } == [])
        #expect(shelf.templates.allSatisfy { $0.symbol == $0.icon })
    }

    @Test func allFortyAreListedInTheirTwelveCategories() async throws {
        let shelf = try #require(await planner().shelf())
        #expect(shelf.templates.count == 40)
        #expect(shelf.categories.count == 12 && Set(shelf.templates.map(\.category)) == Set(shelf.categories.map(\.name)))
        let entry = try #require(shelf.templates.first { $0.id == placement })
        #expect(entry.facts(place: false).hasPrefix("\(entry.steps - 1) steps · \(entry.days) days"))
        #expect(entry.facts(place: true).hasPrefix("Students · "))
    }

    @Test func allFortyAddAsOneChangeAndComeBackWithOneUndo() async throws {
        let app = try planner()
        let all = try #require(await app.shelf()).templates
        #expect(all.count == 40)
        for entry in all {
            let view = await app.view(TemplateUse(id: entry.id))
            let preview = try #require(view.preview, "\(entry.id): \(view.problem ?? "")")
            #expect(view.rows.count == entry.steps && preview.steps.count == entry.steps, "\(entry.id)")
            guard case .added(let id) = app.addTemplate(TemplateUse(id: entry.id, key: preview.key), entry.name) else {
                Issue.record("\(entry.id): \(app.error ?? "not added")")
                continue
            }
            #expect(app.state.branch([id]).count == entry.steps, "\(entry.id)")
            #expect(app.message?.text == "“\(entry.name)” added")
            await app.undoMessage()
            #expect(app.state.visible.isEmpty, "\(entry.id) comes back with one undo")
            app.path = []
        }
    }

    @Test func searchLooksInsideStepsAndACategoryNarrowsTheList() async throws {
        let app = try planner()
        let found = try #require(await app.shelf("mock interview")).templates.map(\.name)
        #expect(found.contains("Placement preparation") && !found.contains("Semester planner"))
        #expect(await app.shelf("zebra")?.templates == [])
        let finance = try #require(await app.shelf("", "Finance")).templates
        #expect(finance.contains { $0.name == "Monthly bills" } && finance.allSatisfy { $0.category == "Finance" })
    }

    // MARK: The preview

    @Test func thePreviewShowsNestedStepsInOrderWithTheirDates() async throws {
        let app = try planner()
        let view = await app.view(TemplateUse(id: placement))
        #expect(view.rows.first?.depth == 0 && view.preview?.start == day(app, 0))
        #expect(try row(view, "Resume and portfolio").depth == 1)
        #expect(try row(view, "Update your resume").depth == 2)
        #expect(try row(view, "The problem and who it was for").depth == 3)
        let titles = Dictionary(uniqueKeysWithValues: view.rows.map { ($0.id, $0.step.title) })
        #expect(app.facts(try row(view, "Ask a senior to review it").step, titles).contains { $0.text == "Waits for Update your resume" })
        let practice = app.whenText(try row(view, "Daily coding practice").step)
        #expect(practice.hasPrefix("Every day from ") && practice.contains("7 PM") && practice.contains(" · until "))
        let mock = try row(view, "Mock interview 1").step
        #expect(app.whenText(mock).hasSuffix(" 5 PM · 1h"))
        #expect(app.facts(mock, titles).contains { $0.text.hasPrefix("Reminds ") && $0.text.hasSuffix(" 4 PM") })
        #expect(app.state.tasks.isEmpty, "Nothing is saved by looking")
    }

    @Test func aStartDateOrADeadlineMovesTheWholePlan() async throws {
        let app = try planner(), college = try list(app, "College"), id = "assignment-submission"
        var use = TemplateUse(id: id, deadline: day(app, 20), listId: college)
        let view = await app.view(use)
        #expect(view.preview?.deadline == day(app, 20) && view.preview?.listName == "College" && view.preview?.byDeadline == true)
        use.key = view.preview?.key
        guard case .added(let first) = app.addTemplate(use, "Assignment") else { Issue.record("Not added"); return }
        #expect(app.state.item(first)?.deadline?.date == day(app, 20) && app.state.item(first)?.listId == college)
        await app.undoMessage()
        let later = await app.view(TemplateUse(id: id, start: day(app, 3)))
        #expect(later.preview?.start == day(app, 3))
        #expect(later.rows.flatMap { $0.step.blocks.map(\.date) + [$0.step.deadline?.date].compactMap(\.self) }.min() == day(app, 3))
    }

    @Test func untickingAParentRemovesItsStepsAndTickingBringsThemBack() async throws {
        let app = try planner(), view = await app.view(TemplateUse(id: placement))
        let research = try row(view, "Company research"), talk = try row(view, "Talk to two seniors")
        #expect(research.under == 6)
        let left = view.rows.without([research.id])
        #expect(left.count == view.rows.count - 6 && left.contains(research) && !left.contains(talk))
        // One step left out by hand stays out when its parent comes back.
        #expect(view.rows.without([research.id, talk.id]).count == left.count)
        #expect(view.rows.without([talk.id]).count == view.rows.count - talk.under)
        let without = await app.view(TemplateUse(id: placement, skip: [research.id]))
        let titles = [String: String]()
        #expect(app.facts(try row(without, "Make one list of applications").step, titles).contains { $0.text.hasPrefix("No longer waits for List 15 companies") })
        guard case .added(let id) = app.addTemplate(TemplateUse(id: placement, skip: [talk.id], key: view.preview?.key), "Placement") else { Issue.record("Not added"); return }
        #expect(app.state.branch([id]).count == view.rows.count - 1 - talk.under)
        #expect(!app.state.visible.contains { $0.title.hasPrefix("Talk to two seniors") })
    }

    @Test func pastStepsAndOverlapsAreToldBeforeAdding() async throws {
        let app = try planner()
        _ = try add(app, "Dinner with Priya", ["block": ["date": day(app, 1), "time": "19:30", "durationMin": 60]])
        let view = await app.view(TemplateUse(id: placement))
        #expect(!view.rows.contains { $0.step.past })
        let busy = view.rows.flatMap { app.facts($0.step, [:]) }.filter(\.strong).map(\.text)
        #expect(busy.contains { $0.hasPrefix("Overlaps Dinner with Priya, tomorrow 7:30 PM") })
        let early = await app.view(TemplateUse(id: placement, start: day(app, -6)))
        #expect(early.rows.contains { $0.step.past })
        #expect(app.facts(try row(early, "Update your resume").step, [:]).first?.text == "In the past")
    }

    @Test func aSecondCopyIsAskedAboutAndADoubleTapAddsOnce() async throws {
        let app = try planner(), id = "laundry-routine"
        app.path = [.templates, .template(id)]
        var use = TemplateUse(id: id, key: await app.view(TemplateUse(id: id)).preview?.key)
        guard case .added(let first) = app.addTemplate(use, "Laundry") else { Issue.record("Not added"); return }
        #expect(app.path == [.templates, .template(id), .item(first)])
        #expect(app.addTemplate(use, "Laundry") == .refused && app.error == nil, "A second tap does nothing")
        #expect(roots(app, "Laundry").count == 1)
        app.path.removeLast()
        #expect(try await entry(app, id).addedDay == app.now.label("d MMM"))
        use.key = await app.view(TemplateUse(id: id)).preview?.key
        #expect(app.addTemplate(use, "Laundry") == .copy("Already added on \(app.now.label("d MMM")). Add another copy?"))
        #expect(app.error == nil && roots(app, "Laundry").count == 1)
        use.again = true
        guard case .added = app.addTemplate(use, "Laundry") else { Issue.record("Not added again"); return }
        #expect(roots(app, "Laundry").count == 2)
        await app.undoMessage()
        #expect(roots(app, "Laundry").map(\.id) == [first], "Only the second copy goes")
    }

    // MARK: Managing

    @Test func aChangedBuiltInIsMarkedAndCanBeReset() async throws {
        let app = try planner(), original = app.store.readTemplate(id: placement)
        app.rename(try await entry(app, placement), to: "Campus placements")
        let changed = try await entry(app, placement)
        #expect(changed.name == "Campus placements" && changed.customised && app.message?.text == "Template renamed")
        #expect(await app.shelf()?.templates.filter(\.customised).count == 1)
        app.reset(changed)
        #expect(app.store.readTemplate(id: placement) == original && app.message?.text == "Template reset")
        await app.undoMessage()
        #expect(try await entry(app, placement).name == "Campus placements")
    }

    @Test func ownTemplatesAreDuplicatedAndDeletedWithUndo() async throws {
        let app = try planner()
        #expect(app.taskToTemplate(try add(app, "Lab record week", ["steps": ["Collect readings", "Draw graphs"]])))
        let own = try #require(await mine(app).first)
        #expect(own.category == "My templates" && own.facts(place: false) == "2 steps")
        app.duplicate(own)
        #expect(app.message?.text == "“Lab record week copy” is in My templates")
        let copy = try #require(await mine(app).first { $0.name == "Lab record week copy" })
        app.path = [.templates, .template(copy.id)]
        app.delete(copy)
        #expect(app.path == [.templates] && app.message?.text == "Template deleted")
        #expect(await mine(app).map(\.id) == [own.id])
        await app.undoMessage()
        #expect(await mine(app).count == 2)
        #expect(app.state.visible.count == 3, "The task is untouched")
    }

    @Test func aTaskOrAWholeListBecomesATemplate() async throws {
        let app = try planner(), goa = try list(app, "Goa trip")
        _ = try add(app, "Book the train", ["listId": goa])
        let pack = try add(app, "Pack", ["listId": goa, "steps": ["Charger"]])
        #expect(app.templateSources(lists: true, "goa") == [TemplateSource(id: goa, name: "Goa trip", place: "")])
        // Only main tasks, the newest first.
        #expect(app.templateSources(lists: false, "").map(\.name) == ["Pack", "Book the train"])
        #expect(app.templateSources(lists: false, "pa") == [TemplateSource(id: pack, name: "Pack", place: "Goa trip")])
        #expect(app.listToTemplate(goa) && app.message?.text == "Template saved")
        #expect(await mine(app).map { "\($0.name) \($0.steps)" } == ["Goa trip 4"])
        #expect(app.taskToTemplate(pack))
        #expect(await mine(app).map { "\($0.name) \($0.steps)" } == ["Goa trip 4", "Pack 2"])
        await app.undoMessage()
        #expect(await mine(app).map(\.name) == ["Goa trip"])
    }

    // MARK: Private

    private func privateTemplate(_ app: Planner) async throws -> (list: String, id: String) {
        unlock(app)
        let therapy = try list(app, "Therapy", isPrivate: true)
        #expect(app.taskToTemplate(try add(app, "Session notes", ["listId": therapy, "steps": ["Write feelings"]])))
        return (therapy, try #require(await mine(app).first).id)
    }

    @Test func lockedPrivateTemplatesNeverShowTheirNames() async throws {
        let app = try planner(), made = try await privateTemplate(app)
        #expect(try await entry(app, made.id).isPrivate)
        app.path = [.templates]
        app.syncPrivacy()
        #expect(app.path == [.templates], "The library itself stays")
        #expect(await mine(app) == [])
        let view = await app.view(TemplateUse(id: made.id))
        #expect(view.entry == nil && view.rows.isEmpty && view.problem != nil)
        #expect(!app.templateSources(lists: true, "").contains { $0.name == "Therapy" })
        #expect(app.templateSources(lists: false, "").isEmpty)
        unlock(app)
        app.path = [.templates, .template(made.id)]
        app.syncPrivacy()
        #expect(app.path == [], "An open Private template closes")
    }

    @Test func aLockHidesWhatWasPrivateInAPublicPreview() async throws {
        let app = try planner(), made = try await privateTemplate(app)
        _ = try add(app, "Doctor", ["listId": made.list, "block": ["date": day(app, 1), "time": "19:30", "durationMin": 60]])
        app.path = [.templates, .template(placement)]
        let open = await app.view(TemplateUse(id: placement))
        #expect(open.unlocked && open.rows.flatMap { app.facts($0.step, [:]) }.contains { $0.text.hasPrefix("Overlaps Doctor") })
        app.syncPrivacy()
        #expect(app.path == [.templates, .template(placement)], "A public template stays open")
        let shut = await app.view(TemplateUse(id: placement))
        let texts = shut.rows.flatMap { app.facts($0.step, [:]) }.map(\.text)
        #expect(!shut.unlocked && texts.contains { $0.hasPrefix("Overlaps private work, tomorrow 7:30 PM") } && !texts.contains { $0.contains("Doctor") })
    }

    // MARK: Size

    @Test func twoHundredStepsAreReadOffTheMainThreadAndAddedTogether() async throws {
        let app = try planner()
        var steps: [[String: Any]] = [["id": "root", "title": "Thesis"]]
        for n in 1...200 {
            steps.append(["id": "s\(n)", "title": "Section \(n)", "parentId": n % 10 == 1 ? "root" : "s\((n - 1) / 10 * 10 + 1)",
                          "blocks": [["id": "b", "date": "2027-01-01", "time": "09:00", "durationMin": 30]]])
        }
        let data = try JSONSerialization.data(withJSONObject: ["id": "", "name": "Thesis", "tasks": steps, "dependencies": [[String: Any]](), "anchor": "2027-01-01"])
        #expect(app.store.saveTemplate(template: String(decoding: data, as: UTF8.self)).contains("\"ok\":true"))
        app.reload()
        let id = try #require(await mine(app).first).id
        let view = await app.view(TemplateUse(id: id))
        #expect(view.rows.count == 201 && view.rows.last?.step.title == "Section 200")
        guard case .added(let root) = app.addTemplate(TemplateUse(id: id, key: view.preview?.key), "Thesis") else { Issue.record("Not added"); return }
        #expect(app.state.branch([root]).count == 201)
        await app.undoMessage()
        #expect(app.state.visible.isEmpty)
    }
}
