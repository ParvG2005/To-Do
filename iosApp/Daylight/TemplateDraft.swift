import SwiftUI

// Moving steps. The main task is the first row, on level 0, and never moves.

enum StepMove: CaseIterable { case up, down, out, into }

extension [NewStep] {
    /// Moves the row `at` and everything under it to before the row `to`, on the level `depth`.
    private func placed(_ at: Int, before to: Int, depth: Int) -> [NewStep] {
        let end = branchEnd(at)
        var rows = self
        rows.nest(at, by: depth - self[at].depth)
        let branch = rows[at..<end]
        rows.removeSubrange(at..<end)
        rows.insert(contentsOf: branch, at: to <= at ? to : to - branch.count)
        return rows
    }
    /// Drops the row `at` on the row `on`: next to it, on the side it came to, or `into` it as its last step.
    func dropped(_ at: Int, on: Int, into: Bool) -> [NewStep] {
        if at == 0 || (at..<branchEnd(at)).contains(on) { return self }
        if on == 0 { return placed(at, before: 1, depth: 1) }
        return into ? placed(at, before: branchEnd(on), depth: self[on].depth + 1)
            : placed(at, before: on > at ? branchEnd(on) : on, depth: self[on].depth)
    }
    /// The row this one sits under.
    func parent(_ at: Int) -> Int? { self[..<at].lastIndex { $0.depth < self[at].depth } }
    /// The rows after a move, or nil when the row `at` can't make it.
    func moved(_ move: StepMove, _ at: Int) -> [NewStep]? {
        guard at > 0, indices.contains(at) else { return nil }
        let depth = self[at].depth, end = branchEnd(at)
        switch move {
        case .up: return above(at).flatMap { row in firstIndex { $0.id == row.id } }.map { dropped(at, on: $0, into: false) }
        case .down: return end < count && self[end].depth == depth ? dropped(at, on: end, into: false) : nil
        case .out: return depth > 1 ? parent(at).map { placed(at, before: branchEnd($0), depth: depth - 1) } : nil
        case .into:
            guard above(at) != nil else { return nil }
            var rows = self
            rows.nest(at, by: 1)
            return rows
        }
    }
}

/// Names dates by counting from the first day of a template.
struct TemplateDays: Equatable {
    let one: Date
    /// "Day 4, 6 PM"
    func name(_ due: Due, _ format: String) -> String {
        let n = (due.date.planDate.flatMap { Calendar.current.dateComponents([.day], from: Calendar.current.startOfDay(for: one), to: $0).day } ?? 0) + 1
        let day = n > 0 ? "Day \(n)" : n == 0 ? "1 day before day 1" : "\(1 - n) days before day 1"
        return due.time == nil ? day : day + ", " + Dates.clock(due.localDate, format)
    }
}

/// What the editor changes in a step. Everything else about it goes back to the store as it was read.
struct StepFields: Decodable, Equatable {
    var notes = "", links = [String](), tags = [String](), priority = "none"
    var deadline: Due?
    var blocks = [WorkBlock]()
    var repeatRule: RepeatRule?
    var alerts = [TaskReminder]()

    var days: [String] { [deadline?.date, repeatRule?.startDate, repeatRule?.until].compactMap(\.self) + blocks.map(\.date) }
    /// With every date moved. `day` moves one, and `by` is how many days that is.
    func moved(by: Int, _ day: (String) -> String) -> StepFields {
        var step = self
        step.deadline = deadline.map { Due(date: day($0.date), time: $0.time, zone: $0.zone) }
        for i in blocks.indices { step.blocks[i].date = day(blocks[i].date); step.blocks[i].epochMillis = nil }
        if let rule = repeatRule { step.repeatRule?.startDate = day(rule.startDate); step.repeatRule?.until = rule.until.map(day) }
        for i in alerts.indices {
            guard let at = alerts[i].epochMillis else { continue }
            var calendar = Calendar(identifier: .gregorian)
            calendar.timeZone = alerts[i].zone.flatMap(TimeZone.init(identifier:)) ?? .current
            let date = calendar.date(byAdding: .day, value: by, to: Date(timeIntervalSince1970: Double(at) / 1000))
            step.alerts[i].epochMillis = date.map { Int64($0.timeIntervalSince1970 * 1000) }
        }
        return step
    }
}
struct StepLink: Decodable, Hashable { let from, to: String }

/// One step of an open template, for the rows of New task.
@MainActor struct StepScene {
    weak var draft: TemplateDraft?
    let id: String
    var title: String { draft?.title(id) ?? "" }
    var days: TemplateDays? { draft?.days }
    var isPrivate: Bool { draft?.isPrivate ?? true }
    func name(_ id: String) -> String { draft?.title(id) ?? "Step" }
    func linkable(before: Bool, matching query: String) -> [NewStep] {
        draft?.linkable(id, before: before).filter { query.clean.isEmpty || $0.title.localizedStandardContains(query.clean) } ?? []
    }
}

/// An open template with its unsaved changes. It lives in the model, so turning the phone changes nothing in it.
/// It is shown as if it were added today, so its first day is today.
@Observable @MainActor final class TemplateDraft {
    private struct Body: Equatable { var steps: [String: StepFields]; var links: [StepLink] }
    private struct Shape: Decodable {
        struct Step: Decodable {
            let id, title: String
            let parentId: String?
            let fields: StepFields
            private enum Key: CodingKey { case id, title, parentId }
            init(from decoder: Decoder) throws {
                let box = try decoder.container(keyedBy: Key.self)
                id = try box.decode(String.self, forKey: .id)
                title = try box.decode(String.self, forKey: .title)
                parentId = try box.decodeIfPresent(String.self, forKey: .parentId)
                fields = try StepFields(from: decoder)
            }
        }
        let name, anchor: String
        let summary: String?
        let tasks: [Step]
        let dependencies: [StepLink]
    }
    /// An empty template, which has no id until it is saved.
    static func blank(_ day: String) -> String {
        let main: [String: Any] = ["id": "root", "title": ""].merging(StepFields.empty) { a, _ in a }
        let all: [String: Any] = ["id": "", "name": "", "anchor": day, "tasks": [main], "dependencies": [Any]()]
        return (try? JSONSerialization.data(withJSONObject: all)).map { String(decoding: $0, as: UTF8.self) } ?? ""
    }

    let id: String, isPrivate: Bool, days: TemplateDays
    /// The text it was read from, to notice a change from somewhere else.
    let text: String
    var name: String
    var summary: String
    private(set) var steps: [NewStep]
    private var body: Body
    /// The step whose fields are open, and those fields.
    private(set) var open: String?
    private(set) var form: Creation?
    /// The step that was just added, until its name has the keyboard.
    var newest: String?

    private let model: Planner
    private let raw: [String: Any], rawSteps: [String: [String: Any]], source: Shape, ahead: Int
    private let first: (name: String, summary: String, steps: [NewStep], body: Body)
    @ObservationIgnored private var before = NSDictionary()
    @ObservationIgnored private var shifted = [Int: [String: String]]()
    @ObservationIgnored private var saved = false

    init?(_ model: Planner, id: String, text: String, isPrivate: Bool) {
        guard let raw = (try? JSONSerialization.jsonObject(with: Data(text.utf8))) as? [String: Any],
              let source = try? JSONDecoder().decode(Shape.self, from: Data(text.utf8)), !source.tasks.isEmpty else { return nil }
        self.model = model
        self.id = id
        self.text = text
        self.isPrivate = isPrivate
        self.raw = raw
        self.source = source
        rawSteps = Dictionary((raw["tasks"] as? [[String: Any]] ?? []).map { ($0["id"] as? String ?? "", $0) }) { a, _ in a }
        let today = Calendar.current.startOfDay(for: model.now)
        days = TemplateDays(one: today)
        let start = (source.tasks.flatMap(\.fields.days) + [source.anchor]).min()?.planDate ?? today
        let ahead = Calendar.current.dateComponents([.day], from: start, to: today).day ?? 0
        self.ahead = ahead
        var known = [String: String]()
        let fields = source.tasks.map { step in
            (step.id, step.fields.moved(by: ahead) { day in
                if let there = known[day] { return there }
                let there = Dates.day((day.planDate ?? today).daysLater(ahead))
                known[day] = there
                return there
            })
        }
        let body = Body(steps: Dictionary(fields) { a, _ in a }, links: source.dependencies)
        let rows = Self.outline(source.tasks)
        name = source.name
        summary = source.summary ?? ""
        steps = rows
        self.body = body
        first = (source.name, source.summary ?? "", rows, body)
        before = NSDictionary(dictionary: template())
    }

    /// The steps in reading order, each above its own. The main task comes first.
    private static func outline(_ steps: [Shape.Step]) -> [NewStep] {
        let children = Dictionary(grouping: steps.dropFirst(), by: \.parentId)
        var rows = [NewStep](), next = [NewStep(id: steps[0].id, title: steps[0].title)]
        while let row = next.popLast() {
            rows.append(row)
            next += (children[row.id] ?? []).reversed().map { NewStep(id: $0.id, title: $0.title, depth: row.depth + 1) }
        }
        return rows
    }

    // MARK: The fields of the open step

    /// The reminder as the rows offer it: without what only this one step knows.
    private static func plain(_ alert: TaskReminder, _ blocks: [WorkBlock]) -> TaskReminder {
        var alert = alert
        alert.id = ""
        if alert.blockId == blocks.first?.id { alert.blockId = nil }
        return alert
    }
    private func fields(_ id: String, _ step: StepFields) -> NewTask {
        var task = NewTask(notes: step.notes, tags: step.tags.joined(separator: ", "), links: step.links.joined(separator: "\n"), priority: step.priority)
        task.due = step.deadline
        task.work = step.blocks.first
        task.more = Array(step.blocks.dropFirst())
        task.rule = step.repeatRule
        task.alerts = step.alerts.filter { $0.kind == "normal" }.map { Self.plain($0, step.blocks) }
        task.waitsOn = body.links.filter { $0.to == id }.map(\.from)
        task.holdsUp = body.links.filter { $0.from == id }.map(\.to)
        return task
    }
    /// The steps with what the open fields say now. Fields that were only looked at leave their step as it was.
    private func current() -> Body {
        guard let form, let id = open, let old = body.steps[id] else { return body }
        let was = fields(id, old), read = form.reading
        var now = form.task
        now.open = []
        guard now != was else { return body }
        var step = old
        if now.notes != was.notes { step.notes = now.notes.clean }
        if now.tags != was.tags { step.tags = now.allTags }
        if now.links != was.links { step.links = now.allLinks }
        step.priority = now.priority
        step.deadline = read.due
        step.blocks = [read.work].compactMap(\.self) + now.more
        step.repeatRule = read.rule
        let sameDates = (step.deadline == nil) == (old.deadline == nil) && step.blocks.isEmpty == old.blocks.isEmpty && (step.repeatRule == nil) == (old.repeatRule == nil)
        let known = Set(step.blocks.map(\.id))
        let alerts = (now.alerts ?? []).flatMap { chosen -> [TaskReminder] in
            var alert = old.alerts.first { $0.kind == "normal" && Self.plain($0, old.blocks) == chosen } ?? chosen
            // One for a block of the repeating task above stays with that block.
            if chosen.blockId != nil || alert == chosen && chosen.anchor == "none" { return [alert] }
            // Its block can have been cleared and set again. The store then ties it to the new one.
            if let block = alert.blockId, !known.contains(block) { alert.blockId = nil }
            return sameDates ? [alert] : [alert].fitted(work: !step.blocks.isEmpty, deadline: step.deadline != nil, repeats: step.repeatRule != nil)
        }
        step.alerts = alerts.reduce(into: []) { if !$0.contains($1) { $0.append($1) } } + old.alerts.filter { $0.kind != "normal" }
        let wanted = now.waitsOn.map { StepLink(from: $0, to: id) } + now.holdsUp.map { StepLink(from: id, to: $0) }
        var next = body
        next.steps[id] = step
        next.links = body.links.filter { $0.from != id && $0.to != id || wanted.contains($0) }
        next.links += wanted.filter { !next.links.contains($0) }
        return next
    }
    /// Opens the fields of one step, or of none. Only one is open at a time.
    func show(_ id: String?) {
        body = current()
        open = id
        form = id.flatMap { id in body.steps[id].map { Creation(model, parent: nil, start: fields(id, $0), scene: StepScene(draft: self, id: id)) } }
    }
    func fields(of id: String) -> StepFields? { body.steps[id] }
    /// The names of the steps each step waits for.
    var waits: [String: [String]] {
        let titles = Dictionary(steps.map { ($0.id, title($0)) }) { a, _ in a }
        return Dictionary(grouping: current().links, by: \.to).mapValues { $0.compactMap { titles[$0.from] } }
    }
    func title(_ id: String) -> String? { steps.first { $0.id == id }.map(title) }
    private func title(_ row: NewStep) -> String {
        !row.title.clean.isEmpty ? row.title : row.id != steps.first?.id ? "Step without a name" : name.clean.isEmpty ? "Main task" : name
    }

    /// The steps that can wait on this one, or with `before` that it can wait on: none it belongs to or that belong
    /// to it, none that is linked already, and none that would end up waiting on each other.
    func linkable(_ id: String, before: Bool) -> [NewStep] {
        guard let at = steps.firstIndex(where: { $0.id == id }) else { return [] }
        let links = current().links
        var taken = Set(links.filter { $0.from == id }.map(\.to) + links.filter { $0.to == id }.map(\.from)), next = [id], reached = Set<String>()
        while let node = next.popLast() {
            guard reached.insert(node).inserted else { continue }
            next += links.filter { before ? $0.from == node : $0.to == node }.map { before ? $0.to : $0.from }
        }
        taken.formUnion(reached)
        taken.formUnion(steps[at..<steps.branchEnd(at)].map(\.id))
        var up = steps.parent(at)
        while let row = up { taken.insert(steps[row].id); up = steps.parent(row) }
        return steps.filter { !taken.contains($0.id) && !$0.title.clean.isEmpty }
    }
    /// A step that was moved inside one it waits on, or around one, can't be saved. Opens the inner one, which is
    /// the one to move out again, and says which two they are.
    func tangle() -> String? {
        let places = Dictionary(steps.enumerated().map { ($0.element.id, $0.offset) }) { a, _ in a }
        func holds(_ a: Int, _ b: Int) -> Bool { (a..<steps.branchEnd(a)).contains(b) }
        for link in current().links {
            guard let from = places[link.from], let to = places[link.to], holds(from, to) || holds(to, from) else { continue }
            show(steps[max(from, to)].id)
            return "“\(title(steps[to]))” waits for “\(title(steps[from]))”. A task can’t wait on its own steps, or a step on its own task."
        }
        return nil
    }

    // MARK: The steps

    /// The name as typed, also between two updates of the screen.
    func name(_ id: String) -> String { steps.first { $0.id == id }?.title ?? "" }
    func rename(_ id: String, _ title: String) { if let at = steps.firstIndex(where: { $0.id == id }) { steps[at].title = title } }
    func arrange(_ next: [NewStep]) { steps = next }
    func move(_ move: StepMove, _ id: String) {
        if let at = steps.firstIndex(where: { $0.id == id }), let next = steps.moved(move, at) { steps = next }
    }
    /// Adds a step after the row `at` with everything under it, or `inside` it as its last one, and opens it.
    func add(at: Int, inside: Bool) {
        let step = NewStep(depth: steps[at].depth + (inside ? 1 : 0))
        steps.insert(step, at: steps.branchEnd(at))
        body.steps[step.id] = StepFields()
        show(step.id)
        newest = step.id
    }
    func remove(_ id: String) {
        guard let at = steps.firstIndex(where: { $0.id == id }), at > 0 else { return }
        let range = at..<steps.branchEnd(at), gone = Set(steps[range].map(\.id))
        if let open, gone.contains(open) { show(nil) }
        steps.removeSubrange(range)
        for id in gone { body.steps[id] = nil }
        body.links.removeAll { gone.contains($0.from) || gone.contains($0.to) }
    }

    // MARK: Saving

    /// The template as it is now, on its own dates again. A new step without a name is left out and what was under it
    /// moves up; a step whose name was cleared keeps the one it had.
    func template() -> [String: Any] {
        let now = current(), names = Dictionary(source.tasks.map { ($0.id, $0.title) }) { a, _ in a }
        var rows = steps
        for i in rows.indices {
            rows[i].title = [rows[i].title.clean, names[rows[i].id] ?? "", i == 0 ? name.clean : ""].first { !$0.isEmpty } ?? ""
        }
        rows = [rows[0]] + Array(rows.dropFirst()).named
        var above = [String](), places = [String: Int]()
        let tasks = rows.map { row in
            above.removeSubrange(min(row.depth, above.count)...)
            let parent = above.last
            above.append(row.id)
            var task = rawSteps[row.id] ?? ["id": row.id]
            task["title"] = row.title
            task["parentId"] = parent ?? NSNull()
            task["order"] = places[parent ?? "", default: 0]
            places[parent ?? "", default: 0] += 1
            write(now.steps[row.id] ?? StepFields(), over: first.body.steps[row.id] ?? StepFields(), into: &task)
            return task
        }
        let ids = Set(rows.map(\.id)), links = now.links.filter { ids.contains($0.from) && ids.contains($0.to) }
        let old = Dictionary((raw["dependencies"] as? [[String: Any]] ?? []).map { (StepLink(from: $0["from"] as? String ?? "", to: $0["to"] as? String ?? ""), $0) }) { a, _ in a }
        var all = raw
        all["name"] = name.clean
        all["summary"] = summary.clean.isEmpty ? nil : summary.clean
        all["tasks"] = tasks
        all["dependencies"] = links.map { old[$0] ?? ["from": $0.from, "to": $0.to] }
        // A template that counts back from its deadline keeps counting from there when the deadline moves.
        if source.tasks[0].fields.deadline?.date == source.anchor, let due = now.steps[rows[0].id]?.deadline { all["anchor"] = back(due.date) }
        return all
    }
    /// Writes only what changed, so everything else stays exactly as it was read.
    private func write(_ step: StepFields, over old: StepFields, into task: inout [String: Any]) {
        guard step != old else { return }
        let kept = step.moved(by: -ahead, back)
        if step.notes != old.notes { task["notes"] = kept.notes }
        if step.links != old.links { task["links"] = kept.links }
        if step.tags != old.tags { task["tags"] = kept.tags }
        if step.priority != old.priority { task["priority"] = kept.priority }
        if step.deadline != old.deadline { task["deadline"] = kept.deadline?.fields ?? NSNull() }
        if step.blocks != old.blocks { task["blocks"] = kept.blocks.map(\.payload) }
        if step.repeatRule != old.repeatRule { task["repeatRule"] = kept.repeatRule?.payload ?? NSNull() }
        if step.alerts != old.alerts {
            let known = Dictionary((task["alerts"] as? [[String: Any]] ?? []).map { ($0["id"] as? String ?? "", $0) }) { a, _ in a }
            task["alerts"] = kept.alerts.map { alert in
                var made = (known[alert.id] ?? [:]).merging(alert.payload) { $1 }
                made["blockId"] = alert.blockId ?? NSNull()
                return made
            }
        }
    }
    private func back(_ day: String) -> String {
        if let there = shifted[-ahead]?[day] { return there }
        let there = Dates.day((day.planDate ?? model.now).daysLater(-ahead))
        shifted[-ahead, default: [:]][day] = there
        return there
    }
    var changed: Bool {
        if name == first.name, summary == first.summary, steps == first.steps, current() == first.body { return false }
        return !before.isEqual(to: template())
    }
    /// Saves it as one change. Without changes there is nothing to save.
    func save() -> Bool {
        // The sheet stays tappable while it closes, and Save can be tapped twice.
        if saved || !id.isEmpty && !changed { return true }
        if let tangle = tangle() { model.error = tangle; return false }
        guard let data = try? JSONSerialization.data(withJSONObject: template()) else { return false }
        saved = model.save("Template saved") { $0.saveTemplate(template: String(decoding: data, as: UTF8.self)) } != nil
        return saved
    }
}
private extension StepFields {
    static var empty: [String: Any] {
        ["notes": "", "links": [Any](), "tags": [Any](), "priority": "none", "blocks": [Any](), "alerts": [Any]()]
    }
}

extension Planner {
    /// Reads a template to edit. "" is a new one. nil when it can't be read.
    func editTemplate(_ id: String) async -> TemplateDraft? {
        if id.isEmpty {
            // Turning the phone comes back to the same draft.
            if let editing, editing.id.isEmpty { return editing }
            editing = TemplateDraft(self, id: "", text: TemplateDraft.blank(Dates.day(now)), isPrivate: false)
            return editing
        }
        // Private can lock while it is read.
        guard let read = await templateText(id), !read.isPrivate || state.unlocked else { return nil }
        if let editing, editing.id == id, editing.text == read.text { return editing }
        editing = TemplateDraft(self, id: id, text: read.text, isPrivate: read.isPrivate)
        return editing
    }
}
