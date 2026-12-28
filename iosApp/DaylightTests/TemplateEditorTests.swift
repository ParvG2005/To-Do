import Foundation
import Testing
@testable import Daylight

/// The step editor of a template, over a real library. Its first day is always today, which it calls day 1.
@MainActor
struct TemplateEditorTests {
    private func planner() throws -> Planner {
        let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return Planner(path: folder.appending(path: "Daylight.sqlite").path)
    }
    private func day(_ app: Planner, _ n: Int) -> String { Dates.day(app.now.daysLater(n)) }
    private func object(_ json: String) throws -> [String: Any] { try #require(JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any]) }
    private func keep(_ app: Planner, _ template: [String: Any]) throws -> String {
        let json = String(decoding: try JSONSerialization.data(withJSONObject: template), as: UTF8.self)
        return try #require(app.save("Template saved") { $0.saveTemplate(template: json) }?.id, "\(app.error ?? "")")
    }
    private func step(_ id: String, _ title: String, _ parent: String?, _ more: [String: Any] = [:]) -> [String: Any] {
        var step: [String: Any] = ["id": id, "title": title]
        step["parentId"] = parent
        return step.merging(more) { $1 }
    }
    private func template(_ name: String, _ steps: [[String: Any]], _ links: [(String, String)] = [], _ anchor: String = "2027-03-01") -> [String: Any] {
        ["id": "", "name": name, "tasks": steps, "dependencies": links.map { ["from": $0.0, "to": $0.1] }, "anchor": anchor]
    }
    /// Trip: Pack (Clothes, Charger), Tickets, Hotel. Tickets is on day 4 and due on day 6, and Hotel waits for it.
    private func trip(_ app: Planner) throws -> String {
        try keep(app, template("Trip", [
            step("root", "Trip", nil), step("pack", "Pack", "root"), step("clothes", "Clothes", "pack"), step("charger", "Charger", "pack"),
            step("tickets", "Tickets", "root", ["notes": "Window seats if there are any", "priority": "high", "deadline": ["date": "2027-03-06"],
                "blocks": [["id": "b", "date": "2027-03-04", "time": "18:00", "durationMin": 30]],
                "alerts": [["id": "a", "anchor": "block", "blockId": "b", "offsetMin": -10]]]),
            step("hotel", "Hotel", "root")], [("tickets", "hotel")]))
    }
    private func edit(_ app: Planner, _ id: String) async throws -> TemplateDraft {
        app.modal = .editTemplate(id)
        return try #require(await app.editTemplate(id), "\(app.error ?? "The template can't be read")")
    }
    private func read(_ app: Planner, _ id: String) throws -> [String: Any] { try #require(try object(app.store.readTemplate(id: id))["template"] as? [String: Any]) }
    private func steps(_ app: Planner, _ id: String) throws -> [[String: Any]] { try #require(try read(app, id)["tasks"] as? [[String: Any]]) }
    private func saved(_ app: Planner, _ id: String, _ step: String) throws -> [String: Any] { try #require(try steps(app, id).first { $0["id"] as? String == step }) }
    private func links(_ app: Planner, _ id: String) throws -> [[String]] {
        (try read(app, id)["dependencies"] as? [[String: Any]] ?? []).map { [$0["from"] as? String ?? "", $0["to"] as? String ?? ""] }
    }
    private func outline(_ app: Planner, _ id: String) throws -> [String] {
        let all = try steps(app, id), parents = Dictionary(uniqueKeysWithValues: all.map { ($0["id"] as! String, $0["parentId"] as? String) })
        return all.map { step in
            var depth = 0, next = step["parentId"] as? String
            while let id = next { depth += 1; next = parents[id] ?? nil }
            return String(repeating: "-", count: depth) + (step["title"] as? String ?? "")
        }
    }
    private func words(_ steps: [NewStep]) -> [String] { steps.map { String(repeating: "-", count: $0.depth) + $0.title } }
    private func at(_ draft: TemplateDraft, _ title: String) throws -> Int { try #require(draft.steps.firstIndex { $0.title == title }, "No step \(title)") }
    private func id(_ draft: TemplateDraft, _ title: String) throws -> String { draft.steps[try at(draft, title)].id }
    /// Opens a step and gives its fields.
    private func open(_ draft: TemplateDraft, _ title: String) throws -> Creation {
        draft.show(try id(draft, title))
        return try #require(draft.form)
    }
    private func entry(_ app: Planner, _ id: String) async throws -> TemplateEntry { try #require(await app.shelf()?.templates.first { $0.id == id }) }

    // MARK: What must not change

    @Test func allFortyComeBackFromTheEditorAsTheyWere() async throws {
        let app = try planner(), all = try #require(await app.shelf()).templates
        #expect(all.count == 40)
        for entry in all {
            let draft = try await edit(app, entry.id), was = NSDictionary(dictionary: try read(app, entry.id))
            #expect(was.isEqual(to: draft.template()), "\(entry.id)")
            // Looking at a step is not a change, whatever it holds.
            for row in draft.steps {
                draft.show(row.id)
                let form = try #require(draft.form), alerts = try #require(form.task.alerts)
                #expect(form.reading.alerts == alerts, "\(entry.id): the reminders of \(row.title) are all shown")
            }
            #expect(!draft.changed && was.isEqual(to: draft.template()), "\(entry.id)")
        }
    }
    @Test func savingWithoutAChangeKeepsTheOriginal() async throws {
        let app = try planner(), draft = try await edit(app, "placement-preparation")
        _ = try open(draft, "Resume and portfolio")
        #expect(draft.save())
        #expect(try await !entry(app, "placement-preparation").customised)
        #expect(app.message == nil && !app.state.canUndo)
    }
    @Test func tasksAddedBeforeStayAsTheyAre() async throws {
        let app = try planner(), trip = try trip(app)
        let key = try #require(await app.view(TemplateUse(id: trip)).preview).key
        _ = app.addTemplate(TemplateUse(id: trip, key: key), "Trip")
        let before = app.state.tasks.map(\.title), draft = try await edit(app, trip)
        draft.rename(try id(draft, "Pack"), "Pack!")
        #expect(draft.save())
        #expect(before.count == 6 && app.state.tasks.map(\.title) == before)
        #expect(try outline(app, trip)[1] == "-Pack!")
    }

    // MARK: Names and steps

    @Test func aChangedBuiltInIsKeptAsYoursAndUndoBringsItBack() async throws {
        let app = try planner(), was = NSDictionary(dictionary: try read(app, "laundry-routine")), draft = try await edit(app, "laundry-routine")
        draft.name = "Sunday laundry"
        #expect(draft.changed && draft.save())
        let changed = try await entry(app, "laundry-routine")
        #expect(changed.name == "Sunday laundry" && changed.customised && app.message?.text == "Template saved")
        await app.undoMessage()
        #expect(try await !entry(app, "laundry-routine").customised)
        #expect(was.isEqual(to: try read(app, "laundry-routine")))
    }
    @Test func stepsAreAddedAndNamed() async throws {
        let app = try planner(), trip = try trip(app), draft = try await edit(app, trip)
        draft.add(at: try at(draft, "Pack"), inside: true)
        #expect(draft.newest == draft.open)
        draft.rename(try #require(draft.open), "Shoes")
        draft.add(at: 0, inside: true)
        draft.rename(try #require(draft.open), "Photos")
        #expect(draft.save())
        #expect(try outline(app, trip) == ["Trip", "-Pack", "--Clothes", "--Charger", "--Shoes", "-Tickets", "-Hotel", "-Photos"])
    }
    @Test func aNewStepLeftWithoutANameIsDroppedAndAClearedOneKeepsItsName() async throws {
        let app = try planner(), trip = try trip(app), draft = try await edit(app, trip)
        draft.rename(try id(draft, "Hotel"), "")
        draft.add(at: 0, inside: true)
        #expect(!draft.changed && draft.save())
        #expect(try outline(app, trip) == ["Trip", "-Pack", "--Clothes", "--Charger", "-Tickets", "-Hotel"])
    }
    @Test func whatIsUnderAStepWithoutANameMovesUp() async throws {
        let app = try planner(), trip = try trip(app), draft = try await edit(app, trip)
        draft.add(at: 0, inside: true)
        draft.add(at: draft.steps.count - 1, inside: true)
        draft.rename(try #require(draft.open), "Photos")
        #expect(draft.save())
        #expect(try outline(app, trip).suffix(2) == ["-Hotel", "-Photos"])
    }
    @Test func stepsMoveWithEverythingUnderThem() async throws {
        let app = try planner(), trip = try trip(app)
        var draft = try await edit(app, trip), pack = try id(draft, "Pack")
        #expect(draft.steps.moved(.up, 1) == nil && draft.steps.moved(.into, 1) == nil && draft.steps.moved(.out, 1) == nil)
        draft.move(.down, pack); draft.move(.down, pack)
        #expect(draft.steps.moved(.down, try at(draft, "Pack")) == nil)
        #expect(StepMove.into.label(draft.steps.above(try at(draft, "Pack"))) == "Move inside Hotel")
        draft.move(.into, pack)
        #expect(draft.save())
        #expect(try outline(app, trip) == ["Trip", "-Tickets", "-Hotel", "--Pack", "---Clothes", "---Charger"])
        draft = try await edit(app, trip); pack = try id(draft, "Pack")
        draft.move(.out, pack)
        #expect(draft.steps.moved(.out, try at(draft, "Pack")) == nil)
        draft.move(.up, pack)
        #expect(draft.save())
        #expect(try outline(app, trip) == ["Trip", "-Tickets", "-Pack", "--Clothes", "--Charger", "-Hotel"])
    }
    @Test func aStepThatMovesOutLeavesTheOthersWhereTheyWere() async throws {
        let app = try planner(), trip = try trip(app), draft = try await edit(app, trip)
        draft.move(.out, try id(draft, "Clothes"))
        #expect(draft.save())
        #expect(try outline(app, trip) == ["Trip", "-Pack", "--Charger", "-Clothes", "-Tickets", "-Hotel"])
    }
    @Test func theInnerStepIsOpenedWhenAStepWaitsOnOneInsideIt() async throws {
        let app = try planner()
        let trip = try keep(app, template("Trip", [step("root", "Trip", nil), step("a", "Pack", "root"), step("b", "Lists", "root")], [("b", "a")]))
        let draft = try await edit(app, trip)
        draft.move(.into, "b")
        #expect(!draft.save() && draft.open == "b")
        #expect(app.error == "“Pack” waits for “Lists”. A task can’t wait on its own steps, or a step on its own task.")
        app.error = nil
        draft.move(.out, "b")
        #expect(draft.save())
        #expect(try outline(app, trip) == ["Trip", "-Pack", "-Lists"])
    }
    @Test func aStepIsDroppedOnAnotherOrInsideIt() {
        let steps = ["R", "-A", "--A1", "-B", "--B1", "-C"].map { row in
            NewStep(id: row, title: row.replacing("-", with: ""), depth: row.count { $0 == "-" })
        }
        #expect(words(steps.dropped(1, on: 3, into: false)) == ["R", "-B", "--B1", "-A", "--A1", "-C"])
        #expect(words(steps.dropped(5, on: 1, into: false)) == ["R", "-C", "-A", "--A1", "-B", "--B1"])
        #expect(words(steps.dropped(1, on: 3, into: true)) == ["R", "-B", "--B1", "--A", "---A1", "-C"])
        #expect(words(steps.dropped(1, on: 4, into: false)) == ["R", "-B", "--B1", "--A", "---A1", "-C"])
        // Nothing goes inside itself, and everything stays under the main task.
        #expect(steps.dropped(1, on: 2, into: true) == steps && steps.dropped(0, on: 3, into: false) == steps)
        #expect(words(steps.dropped(5, on: 0, into: false)) == ["R", "-C", "-A", "--A1", "-B", "--B1"])
    }
    @Test func aRemovedStepTakesItsStepsAndLinksAlong() async throws {
        let app = try planner(), trip = try trip(app), draft = try await edit(app, trip)
        _ = try open(draft, "Clothes")
        draft.remove(try id(draft, "Pack"))
        #expect(draft.open == nil && draft.form == nil)
        draft.remove(try id(draft, "Tickets"))
        draft.remove(try id(draft, "Trip"))
        #expect(draft.save())
        #expect(try outline(app, trip) == ["Trip", "-Hotel"])
        #expect(try links(app, trip) == [])
    }

    // MARK: The fields of a step

    @Test func datesCountFromTheFirstDay() async throws {
        let app = try planner(), trip = try trip(app), draft = try await edit(app, trip)
        let fields = try #require(draft.fields(of: "tickets"))
        #expect(app.whenText(fields.blocks, fields.repeatRule, fields.deadline, draft.days) == "Day 4, 6 PM · 30m · due day 6")
        let form = try open(draft, "Tickets"), read = form.reading
        #expect(read.due.map { app.label($0, draft.days) } == "Day 6 · End of day" && read.work.map { app.label($0, draft.days) } == "Day 4, 6 PM · 30m")
        #expect(read.due?.date == day(app, 5))
        #expect(draft.days.name(Due(date: day(app, -1)), "12") == "1 day before day 1" && draft.days.name(Due(date: day(app, -3)), "12") == "3 days before day 1")
        form.task.setDue(Due(date: day(app, 1)))
        #expect(draft.save())
        let step = try saved(app, trip, "tickets")
        #expect((step["deadline"] as? [String: Any])?["date"] as? String == "2027-03-02")
        #expect((step["blocks"] as? [[String: Any]])?.first?["date"] as? String == "2027-03-04")
        let alert = try #require((step["alerts"] as? [[String: Any]])?.first)
        #expect(alert["id"] as? String == "a" && alert["blockId"] as? String == "b")
    }
    @Test func aTemplateCountedFromItsDeadlineStaysSo() async throws {
        let app = try planner(), id = "assignment-submission"
        #expect(try await entry(app, id).byDeadline)
        let before = try steps(app, id), draft = try await edit(app, id)
        draft.show(draft.steps[0].id)
        draft.form?.task.setDue(Due(date: day(app, 1)))
        #expect(draft.save())
        #expect(try await entry(app, id).byDeadline)
        let after = try steps(app, id)
        let anchor = try read(app, id)["anchor"] as? String
        #expect((after[0]["deadline"] as? [String: Any])?["date"] as? String == anchor)
        #expect((after[0]["deadline"] as? [String: Any])?["date"] as? String != (before[0]["deadline"] as? [String: Any])?["date"] as? String)
        #expect(NSArray(array: Array(before.dropFirst())).isEqual(to: Array(after.dropFirst())))
    }
    @Test func everyFieldIsSavedWithItsStep() async throws {
        let app = try planner(), trip = try trip(app), draft = try await edit(app, trip), form = try open(draft, "Hotel")
        #expect(form.scene != nil && !form.keeps)
        form.task.priority = "medium"
        form.task.setDue(Due(date: day(app, 0)))
        form.task.setWork(WorkBlock(date: day(app, 0), time: "10:00", durationMin: 45))
        form.task.more = [WorkBlock(date: day(app, 1), time: "10:00")]
        form.task.alerts = [TaskReminder(anchor: "block", offsetMin: -30)]
        form.task.notes = "Near the station "
        form.task.tags = "travel, #stay"
        form.task.links = "https://example.com\n"
        #expect(draft.save())
        let step = try saved(app, trip, "hotel"), blocks = try #require(step["blocks"] as? [[String: Any]]), alert = try #require((step["alerts"] as? [[String: Any]])?.first)
        #expect(step["priority"] as? String == "medium" && (step["deadline"] as? [String: Any])?["date"] as? String == "2027-03-01")
        #expect(blocks.map { $0["date"] as? String } == ["2027-03-01", "2027-03-02"] && blocks[0]["durationMin"] as? Int == 45)
        #expect(alert["anchor"] as? String == "block" && alert["offsetMin"] as? Int == -30)
        #expect(step["notes"] as? String == "Near the station" && step["tags"] as? [String] == ["travel", "stay"] && step["links"] as? [String] == ["https://example.com"])
        #expect(try links(app, trip) == [["tickets", "hotel"]])
        // And it can still be added.
        #expect(await app.view(TemplateUse(id: trip)).preview != nil)
    }
    @Test func aReminderFollowsWorkThatIsClearedAndSetAgain() async throws {
        let app = try planner(), trip = try trip(app), draft = try await edit(app, trip), form = try open(draft, "Tickets")
        #expect(form.task.alerts == [TaskReminder(anchor: "block", offsetMin: -10)])
        form.task.setWork(nil)
        form.task.setWork(WorkBlock(date: day(app, 2), time: "09:00"))
        #expect(draft.save())
        #expect((try saved(app, trip, "tickets")["alerts"] as? [[String: Any]])?.map { $0["offsetMin"] as? Int } == [-10])
        // Without work it counts from the deadline.
        let without = try await edit(app, trip)
        try open(without, "Tickets").task.setWork(nil)
        #expect(without.save())
        #expect((try saved(app, trip, "tickets")["alerts"] as? [[String: Any]])?.map { $0["anchor"] as? String } == ["deadline"])
        let again = try await edit(app, trip), next = try open(again, "Tickets")
        next.task.alerts = []
        #expect(again.save())
        #expect((try saved(app, trip, "tickets")["alerts"] as? [Any])?.isEmpty == true)
    }
    @Test func aStepRepeatsFromTheFirstDay() async throws {
        let app = try planner(), trip = try trip(app), draft = try await edit(app, trip), form = try open(draft, "Clothes")
        form.task.setRule(RepeatRule(frequency: "weekly", startDate: day(app, 0)))
        #expect(draft.save())
        let rule = try #require(try saved(app, trip, "clothes")["repeatRule"] as? [String: Any])
        #expect(rule["frequency"] as? String == "weekly" && rule["startDate"] as? String == "2027-03-01")
    }
    @Test func whatTheStoreRefusesIsSaidAndNothingIsLost() async throws {
        let app = try planner(), draft = try await edit(app, "laundry-routine"), form = try open(draft, "Set it up once")
        form.task.setRule(RepeatRule(startDate: day(app, 2)).every("weekly", app.calendar))
        #expect(!draft.save() && draft.changed && draft.form === form)
        #expect(app.error?.contains("Steps of a repeating task can’t have their own dates") == true)
        app.error = nil
        form.task.setRule(nil)
        #expect(draft.save() && app.error == nil)
    }
    @Test func aStepWaitsOnOtherStepsOnly() async throws {
        let app = try planner()
        #expect(app.send("createTask", ["title": "Call the bank"]))
        let trip = try trip(app), draft = try await edit(app, trip), form = try open(draft, "Tickets"), scene = try #require(form.scene)
        // Not itself, the main task, one that already waits on it, or a task outside the template.
        #expect(scene.linkable(before: true, matching: "").map(\.title) == ["Pack", "Clothes", "Charger"])
        #expect(scene.linkable(before: true, matching: "char").map(\.title) == ["Charger"])
        #expect(scene.name("hotel") == "Hotel" && draft.waits["hotel"] == ["Tickets"])
        form.task.waitsOn.append("charger")
        // Charger would then wait on itself.
        #expect(scene.linkable(before: false, matching: "").map(\.title) == ["Pack", "Clothes"])
        form.task.holdsUp = []
        #expect(draft.save())
        #expect(try links(app, trip) == [["charger", "tickets"]])
    }

    // MARK: The sheet

    @Test func leavingWithChangesAsksAndNothingIsStored() async throws {
        let app = try planner(), trip = try trip(app), draft = try await edit(app, trip)
        #expect(!draft.changed)
        let form = try open(draft, "Pack")
        form.task.notes = "Rucksack"
        #expect(draft.changed)
        form.task.notes = ""
        #expect(!draft.changed)
        draft.rename(try id(draft, "Pack"), "Pack!")
        #expect(draft.changed)
        #expect(try outline(app, trip)[1] == "-Pack")
        // Turning the phone comes back to the same draft, and the next edit starts again.
        #expect(await app.editTemplate(trip) === draft)
        app.modal = nil
        #expect(try await edit(app, trip) !== draft)
    }
    @Test func aNewTemplateStartsEmpty() async throws {
        let app = try planner(), draft = try await edit(app, "")
        #expect(draft.steps.count == 1 && !draft.changed && !draft.save())
        #expect(app.error == "Enter a name")
        app.error = nil
        draft.name = "Move house"
        draft.add(at: 0, inside: true)
        draft.rename(try #require(draft.open), "Boxes")
        draft.add(at: 1, inside: false)
        draft.rename(try #require(draft.open), "Van")
        #expect(draft.save() && draft.save(), "The second tap saves nothing more")
        let mine = try #require(await app.shelf()).templates.filter { !$0.builtIn }
        #expect(mine.map(\.name) == ["Move house"])
        #expect(try outline(app, mine[0].id) == ["Move house", "-Boxes", "-Van"])
    }
    @Test func aPrivateDraftGoesWithTheLock() async throws {
        let app = try planner()
        app.store.setUnlocked(unlocked: true); app.reload()
        #expect(app.send("createList", ["name": "Clinic", "isPrivate": true]))
        #expect(app.send("createTask", ["title": "Therapy", "listId": app.state.folders[0].id]))
        #expect(app.taskToTemplate(try #require(app.state.tasks.first).id))
        let id = try #require(await app.shelf()?.templates.first { !$0.builtIn }).id
        app.path = [.templates, .template(id)]
        let draft = try await edit(app, id)
        #expect(draft.isPrivate)
        app.drafts[UUID()] = draft.isPrivate
        app.syncPrivacy()
        #expect(app.modal == nil && app.editing == nil && app.path == [])
        #expect(await app.editTemplate(id) == nil)
    }
    @Test func twoHundredStepsAreReadAndSavedQuickly() async throws {
        let app = try planner()
        let rows = (1...200).map { n in step("s\(n)", "Section \(n)", n % 10 == 1 ? "root" : "s\((n - 1) / 10 * 10 + 1)", ["deadline": ["date": "2027-03-\(n % 28 + 1 < 10 ? "0" : "")\(n % 28 + 1)"]]) }
        let id = try keep(app, template("Thesis", [step("root", "Thesis", nil)] + rows)), clock = ContinuousClock()
        var draft: TemplateDraft?
        let read = try await clock.measure { draft = try await edit(app, id) }
        let form = try #require(draft)
        form.rename("s200", "Last")
        let typed = clock.measure { for _ in 0..<10 { _ = form.changed; _ = form.waits } }
        #expect(read < .seconds(1) && typed < .seconds(1))
        #expect(form.save())
        #expect(try steps(app, id).last?["title"] as? String == "Last")
    }
}
