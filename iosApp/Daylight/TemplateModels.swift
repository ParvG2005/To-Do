import SwiftUI
import DaylightShared

// Templates as the shared library gives them, and the calls the screens make. These are not commands: the older
// template commands belong to the assistant.

struct TemplateCategory: Decodable, Equatable, Identifiable {
    let name, icon: String
    var id: String { name }
}
/// One row of the library. `steps` counts the main task too; `days` is 0 for a routine without an end.
struct TemplateEntry: Decodable, Equatable, Identifiable {
    let id, name, category, summary, icon: String
    let steps, days: Int
    let builtIn, customised, updated, byDeadline, isPrivate: Bool
    var addedAt: Int64?
    /// The shared library names SF Symbols. One this system doesn't have becomes a plain list.
    var symbol: String { UIImage(systemName: icon) == nil ? "list.bullet" : icon }
    var addedDay: String? { addedAt.map { Date(timeIntervalSince1970: Double($0) / 1000).label("d MMM") } }
    /// "Students · 77 steps · 61 days · Added 15 Dec"
    func facts(place: Bool) -> String {
        [place ? category : nil, stepCount(steps - 1), days == 1 ? "1 day" : days > 1 ? "\(days) days" : nil, addedDay.map { "Added " + $0 }]
            .compactMap(\.self).joined(separator: " · ")
    }
}
struct TemplateShelf: Decodable, Equatable { var categories = [TemplateCategory](), templates = [TemplateEntry]() }

func stepCount(_ n: Int) -> String { n == 1 ? "1 step" : "\(n) steps" }

/// What the person chose before adding. A start or a deadline, never both: a template keeps its length.
struct TemplateUse: Encodable, Hashable {
    let id: String
    var start, deadline, listId: String?
    var skip = [String]()
    var key: String?
    var again = false
}
struct TemplateOverlap: Decodable, Equatable {
    let title: String
    /// nil for locked Private work.
    var taskId: String?
    let start: Due
    let times: Int
}
struct TemplateStep: Decodable, Equatable, Identifiable {
    let id, title, notes, priority: String
    var parentId: String?
    let tags: [String]
    let deadline: Due?
    let blocks: [WorkBlock]
    let repeatRule: RepeatRule?
    /// Ids of the steps it waits for, and names of those that were left out.
    let waitsOn, unlinked: [String]
    let reminders: [Int64]
    let past: Bool
    let overlaps: [TemplateOverlap]
}
struct TemplatePreview: Decodable, Equatable {
    let key, start, deadline: String
    let byDeadline: Bool
    var listName: String?
    let steps: [TemplateStep]
}
/// A step and how deep it sits. `under` is how many steps are below it.
struct TemplateRow: Equatable, Identifiable {
    let step: TemplateStep
    let depth, under: Int
    var id: String { step.id }
}
/// What the page shows for one `TemplateUse`. `problem` says why there is no preview.
struct TemplateView: Equatable {
    var entry: TemplateEntry?
    var preview: TemplatePreview?
    var rows = [TemplateRow]()
    var problem: String?
    /// Read while Private was open, so it is not shown once that locks.
    var unlocked = false
}
extension [TemplateRow] {
    /// Steps in reading order, each above its own. The main task comes first.
    init(_ steps: [TemplateStep]) {
        let children = Dictionary(grouping: steps, by: \.parentId)
        var found = [(step: TemplateStep, depth: Int)]()
        var next = steps.prefix(1).map { (step: $0, depth: 0) }
        while let row = next.popLast() {
            found.append(row)
            next += (children[row.step.id] ?? []).reversed().map { (step: $0, depth: row.depth + 1) }
        }
        self = found.enumerated().map { i, row in
            let end = found[(i + 1)...].firstIndex { $0.depth <= row.depth } ?? found.count
            return TemplateRow(step: row.step, depth: row.depth, under: end - i - 1)
        }
    }
    /// What is left when the `skipped` steps go: one of them hides everything below it.
    func without(_ skipped: Set<String>) -> [TemplateRow] {
        var hidden = Int.max
        return filter { row in
            if row.depth <= hidden { hidden = .max }
            defer { if hidden == .max, skipped.contains(row.id) { hidden = row.depth } }
            return hidden == .max
        }
    }
}

/// Reads that take too long for the main thread. The shared store can be read from any thread.
struct TemplateReader: @unchecked Sendable {
    let store: DaylightStore
    private static func decode<T: Decodable>(_ json: String) -> T? { try? JSONDecoder().decode(T.self, from: Data(json.utf8)) }

    func shelf(_ query: String, _ category: String?) -> TemplateShelf? { Self.decode(store.templateLibrary(query: query, category: category)) }
    func view(_ use: TemplateUse, unlocked: Bool) -> TemplateView {
        struct Known: Decodable { var error: String?; var entry: TemplateEntry? }
        let known: Known? = Self.decode(store.readTemplate(id: use.id))
        guard let entry = known?.entry else { return TemplateView(problem: known?.error ?? "Unable to read this template.", unlocked: unlocked) }
        let reply = store.previewTemplate(request: use.json)
        let refused: Known? = Self.decode(reply)
        guard refused?.error == nil, let preview: TemplatePreview = Self.decode(reply) else {
            return TemplateView(entry: entry, problem: refused?.error ?? "Unable to read this template.", unlocked: unlocked)
        }
        return TemplateView(entry: entry, preview: preview, rows: .init(preview.steps), unlocked: unlocked)
    }
    /// The template itself, for the editor. Its keys are sorted, so the same template reads as the same text.
    func text(_ id: String) -> (text: String, isPrivate: Bool)? {
        let reply = Data(store.readTemplate(id: id).utf8)
        guard let all = (try? JSONSerialization.jsonObject(with: reply)) as? [String: Any], let template = all["template"] as? [String: Any],
              let data = try? JSONSerialization.data(withJSONObject: template, options: .sortedKeys) else { return nil }
        return (String(decoding: data, as: UTF8.self), (all["entry"] as? [String: Any])?["isPrivate"] as? Bool ?? true)
    }
    /// One that can't be read counts as Private.
    func isPrivate(_ id: String) -> Bool {
        struct Known: Decodable { let entry: TemplateEntry }
        let known: Known? = Self.decode(store.readTemplate(id: id))
        return known?.entry.isPrivate ?? true
    }
}
private extension Encodable {
    var json: String { (try? JSONEncoder().encode(self)).map { String(decoding: $0, as: UTF8.self) } ?? "" }
}

extension Planner {
    enum TemplateAdded: Equatable { case added(String), copy(String), refused }
    private var templates: TemplateReader { TemplateReader(store: store) }
    func shelf(_ query: String = "", _ category: String? = nil) async -> TemplateShelf? {
        let reader = templates
        return await _Concurrency.Task.detached(priority: .userInitiated) { reader.shelf(query, category) }.value
    }
    func view(_ use: TemplateUse) async -> TemplateView {
        let reader = templates, unlocked = state.unlocked
        return await _Concurrency.Task.detached(priority: .userInitiated) { reader.view(use, unlocked: unlocked) }.value
    }
    func templateText(_ id: String) async -> (text: String, isPrivate: Bool)? {
        let reader = templates
        return await _Concurrency.Task.detached(priority: .userInitiated) { reader.text(id) }.value
    }

    /// Adds a template as one change and opens the new task. A second copy is only added with `again`, so it is asked about.
    func addTemplate(_ use: TemplateUse, _ name: String) -> TemplateAdded {
        // The page stays tappable while the new task slides in, and Add can be tapped twice.
        if case .item = path.last { return .refused }
        var reply = ""
        if let id = save("“\(name)” added", { reply = $0.addFromTemplate(request: use.json); return reply })?.id {
            path.append(.item(id))
            return .added(id)
        }
        struct Refusal: Decodable { let addedAt: Int64 }
        guard (try? JSONDecoder().decode(Refusal.self, from: Data(reply.utf8))) != nil, let question = error else { return .refused }
        error = nil
        return .copy(question)
    }
    func duplicate(_ entry: TemplateEntry) { save("“\(entry.name) copy” is in My templates") { $0.duplicateTemplate(id: entry.id) } }
    func rename(_ entry: TemplateEntry, to name: String) { save("Template renamed") { $0.renameTemplate(id: entry.id, name: name) } }
    func reset(_ entry: TemplateEntry) { save("Template reset") { $0.resetTemplate(id: entry.id) } }
    func delete(_ entry: TemplateEntry) {
        if save("Template deleted", { $0.deleteTemplate(id: entry.id) }) != nil, path.last == .template(entry.id) { path.removeLast() }
    }
    @discardableResult func taskToTemplate(_ id: String) -> Bool { save("Template saved") { $0.templateFromTask(id: id, name: nil) } != nil }
    @discardableResult func listToTemplate(_ id: String) -> Bool { save("Template saved") { $0.templateFromList(id: id, name: nil) } != nil }

    /// The lists or main tasks a template can be made from, the newest task first.
    func templateSources(lists: Bool, _ query: String) -> [TemplateSource] {
        func open(_ list: String?) -> Bool { state.unlocked || state.isPublicList(list) }
        let all = lists ? state.folders.filter { open($0.id) }.map { TemplateSource(id: $0.id, name: $0.name, place: "") }
            : state.visible.filter { $0.parentId == nil && open($0.listId) }.sorted { ($0.createdAt ?? 0) > ($1.createdAt ?? 0) }
                .map { TemplateSource(id: $0.id, name: $0.title, place: state.folder($0.listId)?.name ?? "Inbox") }
        return query.clean.isEmpty ? all : all.filter { $0.name.localizedStandardContains(query.clean) }
    }
    /// The open pages that stay when Private locks: the library, and templates in it that aren't Private.
    var publicTemplatePages: [Page] {
        let stay = path.allSatisfy { page in
            switch page {
            case .templates, .settings, .profile, .goals, .goal, .progress, .focus: true
            // What it lists may be what a Private list or tag held.
            case let .progressTasks(what, ask): ask.tag == nil && state.isPublicList(ask.listId) && (!what.hasPrefix("list:") || what == "list:" || state.isPublicList(String(what.dropFirst(5))))
            case .template(let id): !templates.isPrivate(id)
            default: false
            }
        }
        // A session can always be paused and finished, also one that has to be without its name.
        return stay && path != [.settings] ? path : path.last == .focus ? [.focus] : []
    }

    // MARK: What a step says

    /// "Every day from tomorrow 7 PM · 1h · until Sun 14 Feb", or "Fri 9 Jan 5 PM · 1h · due Mon 12 Jan".
    func whenText(_ step: TemplateStep) -> String { whenText(step.blocks, step.repeatRule, step.deadline) }
    func whenText(_ blocks: [WorkBlock], _ rule: RepeatRule?, _ deadline: Due?, _ days: TemplateDays? = nil) -> String {
        let first = blocks.first
        let length = first.flatMap { $0.time != nil ? $0.durationMin.durationLabel : $0.days > 1 ? "\($0.days) days" : nil }
        let dates = rule.map { [label($0) + ($0.skipWeekends ? " except weekends" : "") + " from " + inline(first?.start ?? Due(date: $0.startDate), days)] }
            ?? blocks.map { name($0.start, days) }
        let ends = [length, rule?.until.map { "until " + inline(Due(date: $0), days) }, deadline.map { (dates.isEmpty ? "Due " : "due ") + inline($0, days) }]
        return (dates + ends.compactMap(\.self)).joined(separator: " · ")
    }
    func overlapText(_ overlap: TemplateOverlap) -> String {
        "Overlaps \(overlap.taskId == nil ? "private work" : overlap.title), \(inline(overlap.start))"
            + (overlap.times > 1 ? ", and on \(overlap.times - 1) more \(overlap.times == 2 ? "day" : "days")" : "")
    }
    /// Everything else to know about a step before adding it. `titles` names the steps it waits for.
    func facts(_ step: TemplateStep, _ titles: [String: String]) -> [TemplateFact] {
        var found = step.past ? [TemplateFact(icon: "clock.arrow.circlepath", text: "In the past", strong: true)] : []
        found += step.overlaps.map { TemplateFact(icon: "square.on.square", text: overlapText($0), strong: true) }
        let waits = step.waitsOn.compactMap { titles[$0] }
        if !waits.isEmpty { found.append(TemplateFact(icon: "link", text: "Waits for " + waits.joined(separator: ", "))) }
        if !step.unlinked.isEmpty { found.append(TemplateFact(icon: "link", text: "No longer waits for " + step.unlinked.joined(separator: ", "))) }
        if let first = step.reminders.first {
            let at = Dates.due(Date(timeIntervalSince1970: Double(first) / 1000), timed: true)
            found.append(TemplateFact(icon: "bell", text: "Reminds " + inline(at) + (step.reminders.count > 1 ? " and \(step.reminders.count - 1) more" : "")))
        }
        return found
    }
}
struct TemplateSource: Identifiable, Equatable { let id, name, place: String }
/// One statement about a step, with its symbol.
struct TemplateFact: Equatable { let icon, text: String; var strong = false }
