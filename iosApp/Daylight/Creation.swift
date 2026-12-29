import SwiftUI

/// A subtask while it is typed. `depth` 0 sits directly under the task, 1 under the one above it, and so on.
struct NewStep: Codable, Equatable, Identifiable {
    var id = UUID().uuidString, title = "", depth = 0
}
struct TrackerPick: Codable, Equatable { var trackerId: String; var values = [TrackValue]() }
/// The past task a suggestion came from, and what the sheet held before it was used.
struct UsedSuggestion: Codable, Equatable {
    let id, name: String
    var prerequisites = [String]()
    var linksTracker = false
    /// The day it filled in, or one that was typed before it was used.
    var day: String?
    var before = [NewTask]()
}

/// Everything the New task sheet holds. It is also the draft, so changing the layout, closing the sheet and restarting
/// the app all keep it. Dates set by hand win over typed ones, and typed ones over the `day` the sheet was opened on.
struct NewTask: Codable, Equatable {
    var title = "", listId: String?
    var notes = "", tags = "", links = "", priority = "none"
    var due: Due?
    var work: WorkBlock?
    var more = [WorkBlock]()
    var rule: RepeatRule?
    /// nil is the usual reminders from Settings, and an empty list is none.
    var alerts: [TaskReminder]?
    var waitsOn = [String](), holdsUp = [String]()
    var tracker: TrackerPick?
    var steps = [NewStep]()
    var suggestion: UsedSuggestion?
    /// The day shown in Plan when the sheet was opened.
    var day: String?
    /// The empty hour of the timeline that was tapped.
    var hour: String?
    var dropDay = false
    /// Typed parts taken back with their ×.
    var dropDue = false, dropWork = false, dropRule = false
    /// The typed day is when to work on it, not when it is due.
    var asWork = false
    /// The groups that are open.
    var open = [String]()

    /// Reads a draft. Fields it doesn't have yet keep their defaults, so an update never loses one.
    static func read(_ draft: String) -> NewTask? {
        guard let saved = try? JSONSerialization.jsonObject(with: Data(draft.utf8)) as? [String: Any],
              let data = try? JSONSerialization.data(withJSONObject: NewTask().payload.merging(saved) { $1 }) else { return nil }
        return try? JSONDecoder().decode(NewTask.self, from: data)
    }

    /// Something the person would miss. A list or a day filled in for them is not.
    var started: Bool {
        var typed = self
        typed.listId = nil; typed.day = nil; typed.hour = nil; typed.open = []
        typed.dropDay = false; typed.dropDue = false; typed.dropWork = false; typed.dropRule = false; typed.asWork = false
        typed.title = title.clean; typed.notes = notes.clean; typed.tags = tags.clean; typed.links = links.clean
        typed.steps = steps.filter { !$0.title.clean.isEmpty }
        return typed != NewTask()
    }

    var hashtags: [String] { words.filter(Self.isTag).map { String($0.dropFirst()) } }
    /// The title without its #tags: what is read for dates.
    var input: String { hashtags.isEmpty ? title.clean : words.filter { !Self.isTag($0) }.joined(separator: " ") }
    private var words: [Substring] { title.split(whereSeparator: \.isWhitespace) }
    private static func isTag(_ word: Substring) -> Bool { word.wholeMatch(of: /#[\p{L}\p{N}_\-]+/) != nil }
    var allTags: [String] {
        (tags.components(separatedBy: CharacterSet(charactersIn: ",\n")).map { $0.clean.trimmingPrefix("#").description.clean } + hashtags)
            .filter { !$0.isEmpty }.distinct
    }
    var allLinks: [String] { links.nonemptyLines.distinct }

    mutating func type(_ text: String) {
        guard text != title else { return }
        title = text
        if suggestion == nil { dropDue = false; dropWork = false; dropRule = false }
    }
    mutating func setDue(_ value: Due?) { due = value; if value == nil { dropDue = true } }
    mutating func setWork(_ value: WorkBlock?) { work = value; if value == nil { dropWork = true; dropDay = true } }
    mutating func setRule(_ value: RepeatRule?) { rule = value; if value == nil { dropRule = true } }

    /// The day the next task starts with: one that was chosen, or the one the sheet was opened on. Never one that was only typed.
    var keptDay: String? {
        if let work, work.date != suggestion?.day { return work.date }
        if let suggestion { return work == nil ? nil : suggestion.before.first?.keptDay }
        return dropDay ? nil : day
    }

    /// The dates, repeat and reminders that a save would use, with `parsed` read from the title.
    func read(_ parsed: CaptureResult) -> Reading {
        // Text with only a time is read as today, or tomorrow once that time has passed. On a chosen day it means that day.
        let named = parsed.phrase?.contains(/\b(?:today|tonight|\w*tomorrow|tmrw|tmr|in \d+|every|everyday|daily|(?:mon|tue|wed|thu|fri|sat|sun|jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*)\b/.ignoresCase()) == true
        func there(_ date: String) -> String { named ? date : day ?? date }
        var typed = parsed.deadline
        if let due = typed, due.time != nil { typed = Due(date: there(due.date), time: due.time, zone: due.zone) }
        var typedWork = parsed.block
        if let block = typedWork { typedWork?.date = there(block.date); typedWork?.epochMillis = nil }
        else if asWork, let typed { typedWork = WorkBlock(date: typed.date, time: typed.time, zone: typed.zone) }
        let opened = day.flatMap { dropDay || hour == nil && typed?.date == $0 ? nil : WorkBlock(date: $0, time: hour, zone: hour.map { _ in TimeZone.current.identifier }) }
        var due = self.due ?? (dropDue || asWork ? nil : typed)
        var work = self.work ?? (dropWork ? nil : typedWork) ?? opened
        var rule = dropRule ? nil : self.rule ?? parsed.repeatRule
        // "every Tue" begins on its first Tuesday, not on the day it was typed or the sheet was opened on.
        if let said = rule, self.rule == nil, self.due == nil, self.work == nil, let from = [due?.date, work?.date].compactMap(\.self).min(),
           let first = said.first(from: from), let begun = from.planDate, let start = first.planDate {
            let days = Calendar.current.dateComponents([.day], from: begun, to: start).day ?? 0
            func later(_ date: String) -> String { date.planDate.map { Dates.day($0.daysLater(days)) } ?? date }
            rule?.startDate = first
            if days > 0, let old = due { due = Due(date: later(old.date), time: old.time, zone: old.zone) }
            if days > 0, let old = work { work?.date = later(old.date); work?.epochMillis = nil }
        }
        // A typed reminder belongs to the work, else to the deadline. One set by hand keeps the date it was set for.
        let alerts = self.alerts.map { $0.fitted(work: work != nil, deadline: due != nil, repeats: rule != nil) }
            ?? (parsed.alerts.isEmpty ? nil : parsed.alerts.anchored(work: work != nil, deadline: due != nil, repeats: rule != nil))
        // "Fri" or "today" is a day that can be either; "5 PM" on a chosen day already belongs to that day.
        let swaps = self.due == nil && (asWork ? self.work == nil && !dropWork : work == nil && !dropDue)
        // Once every typed date was taken back, its words belong to the title again.
        let kept = parsed.deadline != nil && !(asWork ? dropWork : dropDue) || parsed.block != nil && !dropWork
            || parsed.repeatRule != nil && !dropRule || !parsed.alerts.isEmpty
        return Reading(title: kept || !(dropDue || dropWork || dropRule) ? parsed.title.clean : input, due: due, work: work, rule: rule,
                       alerts: alerts, day: swaps ? typed?.date : nil)
    }

    /// Steps as the shared store takes them. Blank rows are left out, and what was under them moves up.
    var tree: [[String: Any]] {
        let rows = steps.named
        func under(_ from: Int, _ depth: Int) -> ([[String: Any]], Int) {
            var made = [[String: Any]](), i = from
            while i < rows.count, rows[i].depth >= depth {
                let (inside, next) = under(i + 1, rows[i].depth + 1)
                made.append(["title": rows[i].title.clean, "steps": inside])
                i = next
            }
            return (made, i)
        }
        return under(0, 0).0
    }
}
extension [String] {
    var distinct: [String] { reduce(into: []) { if !$0.contains($1) { $0.append($1) } } }
}
extension [NewStep] {
    /// Where the rows under `at` end.
    func branchEnd(_ at: Int) -> Int { indices.first { $0 > at && self[$0].depth <= self[at].depth } ?? count }
    /// Without the rows that have no name. What was under them moves up.
    var named: [NewStep] {
        var rows = self
        for i in indices.reversed() where self[i].title.clean.isEmpty { rows.nest(i, by: -1); rows.remove(at: i) }
        return rows
    }
    /// Moves the row `at` and everything under it one level in or out.
    mutating func nest(_ at: Int, by: Int) { for i in at..<branchEnd(at) { self[i].depth += by } }
    /// The row that takes `at` in when it moves one level in: the nearest one above on the same level.
    func above(_ at: Int) -> NewStep? {
        self[..<at].last { $0.depth <= self[at].depth }.flatMap { $0.depth == self[at].depth ? $0 : nil }
    }
}
extension [TaskReminder] {
    /// A reminder follows the date it was set for. When that date is gone it follows the one there is, or goes too.
    func fitted(work: Bool, deadline: Bool, repeats: Bool) -> [TaskReminder] {
        flatMap { alert -> [TaskReminder] in
            let there = ["none": true, "block": work, "deadline": deadline, "occurrence": repeats][alert.anchor] ?? false
            return there ? [alert] : [alert].anchored(work: work, deadline: deadline, repeats: repeats)
        }
    }
}

/// What the title and the fields come to. `day` is a typed day that one tap turns from a deadline into work, or back.
struct Reading {
    let title: String
    let due: Due?
    let work: WorkBlock?
    let rule: RepeatRule?
    let alerts: [TaskReminder]?
    let day: String?

    /// The dates that get their usual reminder from Settings, because none of the chosen ones is for them.
    func usual(_ defaults: DefaultReminders) -> [String] {
        let own = Set((alerts ?? []).map(\.anchor))
        // An empty choice is none at all. A reminder at a time of its own leaves the dates theirs.
        if alerts?.isEmpty == true { return [] }
        var names = [String]()
        if let work, !own.contains("block"), work.time == nil ? defaults.allDayTime != nil : defaults.blockMin != nil { names.append("work time") }
        if let due, !own.contains("deadline"), due.time == nil ? defaults.dateTime != nil : defaults.timedMin != nil { names.append("deadline") }
        if let rule, work == nil, due == nil, !own.contains("occurrence"),
           rule.times.isEmpty ? defaults.allDayTime != nil : defaults.recurringMin != nil { names.append("repeat") }
        return names
    }
}

/// One open New task sheet. It lives in the model, so turning or folding the phone changes nothing in it.
@Observable @MainActor final class Creation {
    private let model: Planner
    let parent: String?
    /// Set when the fields are those of a step in a template.
    let scene: StepScene?
    var task: NewTask
    private(set) var parsed = CaptureResult(title: "", deadline: nil, suggestions: [])
    /// The title and list `parsed` was read from. Reading runs in the shared core on the main thread, so the sheet
    /// waits for a pause in typing; saving always reads first.
    @ObservationIgnored private var read = Input(text: "", list: nil)
    struct Input: Equatable { var text: String; var list: String? }
    var input: Input { Input(text: task.input, list: task.listId) }
    /// Whether every field shows, or only the few most used.
    var allFields: Bool
    @ObservationIgnored private var kept: NewTask
    /// What Add another carried over. On its own it is nothing to lose.
    private var carried: NewTask?
    /// Added or discarded: nothing more is saved from this sheet.
    private var closed = false

    init(_ model: Planner, parent: String?, start: NewTask, scene: StepScene? = nil) {
        self.model = model
        self.scene = scene
        self.parent = parent
        task = start
        kept = start
        allFields = Self.showsAllFields
        reparse()
    }

    /// The layout last chosen on this phone: every field until the person chooses fewer.
    static var showsAllFields: Bool {
        get { UserDefaults.standard.object(forKey: "creation.allFields") as? Bool ?? true }
        set { UserDefaults.standard.set(newValue, forKey: "creation.allFields") }
    }
    static func resetLayout() { UserDefaults.standard.removeObject(forKey: "creation.allFields") }
    func switchLayout() { allFields.toggle(); Self.showsAllFields = allFields }

    var reading: Reading { task.read(parsed) }
    var started: Bool {
        var now = task
        now.open = []
        return now.started && now != carried
    }
    /// A step is never the one draft: it belongs to the task it was opened from.
    var keeps: Bool { parent == nil && scene == nil }
    var ready: Bool { !task.input.isEmpty && !closed }
    var isPrivate: Bool {
        if let scene { return scene.isPrivate }
        return !model.state.isPublic([parent].compactMap(\.self) + task.waitsOn + task.holdsUp) || !model.state.isPublicList(task.listId)
            || task.tracker.map { model.state.tracking.item($0.trackerId)?.isPrivate != false } == true
    }

    func reparse() {
        guard input != read else { return }
        read = input
        parsed = read.text.isEmpty ? CaptureResult(title: "", deadline: nil, suggestions: []) : model.parse(read.text, list: read.list)
    }
    func dismiss(_ suggestion: Suggestion) {
        if model.send("dismissSuggestion", ["id": suggestion.id]) { parsed.suggestions.removeAll { $0.id == suggestion.id } }
    }

    /// Fills in a suggestion. What was already typed or chosen by hand stays.
    func use(_ preset: Suggestion) {
        reparse()
        let now = reading, typed = parsed.alerts
        var next = task
        next.title = preset.name
        next.listId = task.listId ?? (parent == nil ? preset.listId : nil)
        next.tags = (task.allTags + preset.tags).distinct.joined(separator: ", ")
        if task.priority == "none" { next.priority = preset.priority }
        let names = task.steps.map(\.title)
        next.steps += preset.steps.filter { !names.contains($0) }.map { NewStep(title: $0) }
        next.due = now.due ?? preset.deadline
        next.rule = now.rule ?? preset.repeatRule
        next.work = now.work ?? preset.block
        if next.work == nil, next.rule == nil, let minutes = preset.durationMin {
            next.work = model.suggestWork(before: next.due, minutes: minutes)
        }
        if task.alerts == nil { next.alerts = !typed.isEmpty ? now.alerts : preset.alerts.isEmpty ? nil : preset.alerts }
        if task.tracker == nil, let link = preset.trackerLink, model.state.tracking.item(link.trackerId)?.isPrivate == false {
            next.tracker = TrackerPick(trackerId: link.trackerId, values: link.values)
        }
        // The name is a title now, not words to read dates from.
        next.dropDue = true; next.dropWork = true; next.dropRule = true; next.dropDay = true
        next.suggestion = UsedSuggestion(id: preset.id, name: preset.name, prerequisites: preset.prerequisites,
                                         linksTracker: preset.trackerLink != nil, day: next.work?.date, before: [task])
        task = next
        reparse()
    }
    func revertSuggestion() {
        guard let before = task.suggestion?.before.first else { return }
        task = before
        reparse()
    }

    /// Writes the draft when it changed. One about something Private stays in memory.
    func keep() {
        guard keeps, !closed, task != kept else { return }
        kept = task
        if started { model.keepDraft(task) } else { model.forgetDraft() }
    }

    func discard() {
        closed = true
        if keeps { model.forgetDraft() }
    }

    /// Saves the task as one change. With `another` the sheet stays for the next one in the same list and on the day that was chosen.
    func save(another: Bool = false) -> Bool {
        // The sheet stays tappable while it closes, and Add can be tapped twice.
        guard ready else { return false }
        reparse()
        let now = reading
        var fields: [String: Any] = [
            "title": now.title.isEmpty ? task.input : now.title, "notes": task.notes.clean, "links": task.allLinks, "tags": task.allTags,
            "priority": task.priority, "blocks": (([now.work].compactMap(\.self)) + task.more).map(\.payload),
            "waitsOn": task.waitsOn, "holdsUp": task.holdsUp, "steps": task.tree
        ]
        fields["listId"] = task.listId
        fields["parentId"] = parent
        fields["deadline"] = now.due?.fields
        fields["repeatRule"] = now.rule?.payload
        fields["alerts"] = now.alerts?.map(\.payload)
        fields["tracker"] = task.tracker?.payload
        let used = task.suggestion
        // The store links a suggestion's tracker by itself, so one taken off here has to go without its suggestion.
        fields["suggestionId"] = used?.linksTracker == true && task.tracker == nil ? nil : used?.id
        fields["prerequisites"] = used?.prerequisites
        let skipped = model.state.unmatchedPrerequisites(used?.prerequisites ?? [], parent: parent).count
        let message = another ? "“\(fields["title"] ?? "")” added" : parent == nil ? "Task added" : "Step added"
        guard model.create(fields, skipped == 0 ? message : message + " · \(skipped) not linked", view: !another) else { return false }
        if keeps { model.forgetDraft() }
        guard another else { closed = true; return true }
        // As the day the sheet was opened on, so that a date typed next wins over it.
        var next = NewTask(listId: task.listId, day: task.keptDay, open: task.open)
        task = next
        kept = next
        next.open = []
        carried = next
        reparse()
        return true
    }
}

extension Planner {
    /// The sheet that is open for this place, or a new one: the unfinished draft, else the open list and the day in Plan.
    func creation(list: String?, parent: String?) -> Creation {
        if let creating { return creating }
        var start = parent == nil ? unfinished() ?? NewTask(listId: list) : NewTask(listId: list)
        if parent == nil, start.day == nil, !start.started, tab == .plan, path.isEmpty, let planDay { start.day = Dates.day(planDay) }
        if parent == nil, let slot { start.day = slot.day; start.hour = slot.time; start.dropDay = false }
        slot = nil
        let form = Creation(self, parent: parent, start: start)
        creating = form
        return form
    }
    /// Keeps `task` as the one unfinished task. One about something Private stays in memory, until the lock.
    func keepDraft(_ task: NewTask) {
        struct Reply: Decodable { var saved: Bool? }
        guard let data = try? JSONEncoder().encode(task) else { return }
        let reply = try? JSONDecoder().decode(Reply.self, from: Data(store.saveDraft(draft: String(decoding: data, as: UTF8.self)).utf8))
        unsavedDraft = reply?.saved == true ? nil : task
    }
    func forgetDraft() {
        unsavedDraft = nil
        _ = store.clearDraft()
    }
    /// The unfinished task, without what was deleted since.
    func unfinished() -> NewTask? {
        guard var task = unsavedDraft ?? store.draft().flatMap(NewTask.read) else { return nil }
        if !state.folders.contains(where: { $0.id == task.listId }) { task.listId = nil }
        task.waitsOn.removeAll { state.item($0) == nil }
        task.holdsUp.removeAll { state.item($0) == nil }
        if state.tracking.item(task.tracker?.trackerId ?? "")?.active != true { task.tracker = nil }
        return task
    }
}
