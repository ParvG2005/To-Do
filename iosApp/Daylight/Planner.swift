import SwiftUI
import DaylightShared

/// The assistant request limit, counted as Unicode code points. It follows the hosted model the store is set to
/// (300 characters for the small model, 1,000 for the large one).
enum AssistantRequestLimit {
    static func max(_ store: DaylightStore) -> Int { Int(store.assistantModel.requestLimit) }
    static func length(_ text: String) -> Int { Int(AssistantLimitKt.assistantRequestLength(text: text)) }
    static func clamp(_ text: String, limit: Int) -> String { AssistantLimitKt.assistantClampRequest(text: text, limit: Int32(limit)) }
}

struct TaskFolder: Decodable, Identifiable {
    let id, name, color, icon: String
    let isPrivate, archived: Bool
    let deletedAt: Int64?
}
struct Item: Decodable, Identifiable {
    struct Change: Decodable { let at: Int64; let done: Bool; var overrideBlocked: Bool? }
    let id, title, notes, priority: String
    let links, tags: [String]
    let listId, parentId: String?
    let order, total, completed: Int
    let done, trashRoot: Bool
    let history: [Change]
    let deletedAt: Int64?
    let deadline: Due?
    var blocks = [WorkBlock]()
    var repeatRule: RepeatRule?
    var blockedBy = [String]()
    var reopenedPrerequisite = false, warning = false
    var nextOccurrenceId: String?
    var missed = 0
    var alerts = [TaskReminder]()
    var readyToStart = false
    /// Its deadline is near. Worked out in the shared core, and never set once it is done or overdue.
    var dueSoon: Bool?
    /// Changes to the deadline. The shared core counts slips from the first list, so the rest are kept apart. Both are left out when empty.
    var deadlineMoves, otherDeadlineMoves: [DeadlineMove]?
    var createdAt: Int64?
    /// How long the person said it takes.
    var estimateMin: Int?
    var deadlineHistory: [DeadlineMove] { ((deadlineMoves ?? []) + (otherDeadlineMoves ?? [])).sorted { $0.at < $1.at } }
    var ready: Bool { !done && blockedBy.isEmpty }
}
struct Due: Codable, Equatable {
    let date: String
    var time: String?
    var zone: String?
    var epochMillis: Int64?
    var fields: [String: Any] {
        var d = ["date": date]
        d["time"] = time
        d["zone"] = zone
        return d
    }
    init(date: String, time: String? = nil, zone: String? = nil, epochMillis: Int64? = nil) {
        self.date = date; self.time = time; self.zone = zone; self.epochMillis = epochMillis
    }
    init(_ shared: Deadline) { self.init(date: shared.date, time: shared.time, epochMillis: shared.epochMillis?.int64Value) }
    var localDate: Date {
        if let epochMillis { return Date(timeIntervalSince1970: Double(epochMillis)/1000) }
        return Dates.format("yyyy-MM-dd HH:mm").date(from: date + " " + (time ?? "00:00")) ?? .distantFuture
    }
    func overdue(at now: Date) -> Bool {
        time == nil ? date < Dates.day(now) : localDate <= now
    }
    func label(_ now: Date, _ mode: String) -> String {
        let cal = Calendar.current
        let day = cal.isDate(localDate, inSameDayAs: now) ? "Today" :
            cal.isDate(localDate, inSameDayAs: cal.date(byAdding: .day, value: 1, to: now) ?? now) ? "Tomorrow" :
            localDate.label("EEE d MMM")
        guard time != nil else { return day }
        return day + " " + Dates.clock(localDate, mode)
    }
}
enum Dates {
    static func format(_ pattern: String) -> DateFormatter {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.calendar = Calendar(identifier: .gregorian)
        f.dateFormat = pattern
        return f
    }
    static func day(_ value: Date) -> String { format("yyyy-MM-dd").string(from: value) }
    /// Days from one stored day to another.
    static func between(_ from: String, _ to: String) -> Int? {
        guard let a = from.planDate, let b = to.planDate else { return nil }
        return Calendar.current.dateComponents([.day], from: a, to: b).day
    }
    /// "7 – 13 Dec", or "28 Dec – 3 Jan" across two months.
    static func span(_ first: Date, _ last: Date) -> String {
        first.label(first.label("MMM") == last.label("MMM") ? "d" : "d MMM") + " – " + last.label("d MMM")
    }
    /// DESIGN Type: minutes only when not zero ("3 PM", "3:30 PM"); 24-hour "15:00". "system" follows the locale's 12/24-hour choice.
    static func clock(_ value: Date, _ mode: String = "system") -> String {
        let uses24 = mode == "24" || (mode == "system" && !(DateFormatter.dateFormat(fromTemplate: "j", options: 0, locale: .current) ?? "a").contains("a"))
        if uses24 { return format("HH:mm").string(from: value) }
        return format(Calendar.current.component(.minute, from: value) == 0 ? "h a" : "h:mm a").string(from: value)
    }
    static func due(_ value: Date, timed: Bool) -> Due {
        Due(date: day(value), time: timed ? format("HH:mm").string(from: value) : nil,
            zone: timed ? TimeZone.autoupdatingCurrent.identifier : nil)
    }
}
struct Recipe: Decodable, Identifiable { let id, name: String; let count: Int; var lastUsedAt: Int64?; var sections: [String]? }
struct Suggestion: Decodable, Identifiable {
    var trackerLink: TrackLink?
    let id, name, priority: String
    let tags, steps: [String]
    let listId: String?
    var durationMin: Int?
    var timeOfDay: String?
    var weekdays = [Int]()
    var repeatRule: RepeatRule?
    var prerequisites = [String]()
    var seen = 0, accepted = 0, dismissed = 0
    var muted = false, pinned = false
    var source = "built-in"
    var alerts = [TaskReminder]()
    var block: WorkBlock?
    var deadline: Due?
    var lastUsedAt: Int64?
}
struct CaptureResult: Decodable { var phrase: String?; var alerts = [TaskReminder](); let title: String; let deadline: Due?; var suggestions: [Suggestion]; var block: WorkBlock?; var repeatRule: RepeatRule? }
struct DisplayOptions: Decodable {
    var alertDefaults = DefaultReminders()
    struct WorkHours: Decodable, Equatable { let start, end: String }
    /// Minutes for each weekday, Sunday first. A weekday (1 is Sunday) in `noCapacity` has none, and its number here is 0.
    var capacity = [120,360,360,360,360,360,120], pauseLearning = false
    var noCapacity: [Int]?
    /// When work may be suggested. nil is any time from 8 AM to 10 PM.
    var workHours: WorkHours?
    var capacities: [Int?] { capacity.enumerated().map { noCapacity?.contains($0+1) == true ? nil : $1 } }
    var appearance = "system", firstWeekday = 0, timeFormat = "system", lockDelay = 0
}
struct LibraryState: Decodable {
    var tracking = TrackData()
    var dependencies = [TaskEdge]()
    var ranges = [SavedPeriod]()
    var memory = [Suggestion]()
    var lists: [TaskFolder] = []
    var tasks: [Item] = []
    var templates: [Recipe] = []
    var presets: [Suggestion] = []
    var settings = DisplayOptions()
    var canUndo = false, canRedo = false, unlocked = false, privateCount = 0
    var folders: [TaskFolder] { lists.filter { $0.deletedAt == nil && !$0.archived } }
    func folder(_ id: String?) -> TaskFolder? { lists.first { $0.id == id } }
    func item(_ id: String) -> Item? { tasks.first { $0.id == id && $0.deletedAt == nil } }
    var visible: [Item] {
        let valid = Set(folders.map(\.id))
        return tasks.filter { $0.deletedAt == nil && ($0.listId.map(valid.contains) ?? true) }
    }
    func children(_ id: String) -> [Item] { tasks.filter { $0.parentId == id && $0.deletedAt == nil } }
    func roots(_ list: String?) -> [Item] { tasks.filter { $0.parentId == nil && $0.deletedAt == nil && $0.listId == list } }
}
enum Page: Hashable {
    case tracker(String), trackExcuses(String)
    case notifications, healthAccess, backup, pro
    case template(String)
    case folder(String), item(String), settings, trash, search, templates, archive, memory, capacity, tags, arrange
    case profile, goals, goal(String)
    case progress(ProgressRequest), progressTasks(String, ProgressRequest)
    /// A Smart List and its filter, a project or one branch of it, and the tasks one change made ready.
    case smart(String), smartFilter(String), project(String), ready([String])
    case focus
    /// Has a text field on the page itself, so what is below it must stay above the keyboard.
    var takesTyping: Bool {
        switch self {
        case .search, .templates, .trackExcuses, .smartFilter, .project: true
        default: false
        }
    }
}
enum Modal: Identifiable {
    case trackStart, trackEdit(Tracker), trackLog(LogContext), trackDay(String,String), trackAmounts(String)
    case capture(String?, String?, Bool), folder(String?), schedule([String]), move([String]), tags([String])
    case deadline([String],occurrence:String? = nil), block(String,WorkBlock,String?), repeatTask(String), links(String,Bool)
    case postpone(PlanEvent), memory(Suggestion), catchUp
    case shift(PlanEvent), overlap(Clash,String), over(String), priorities, evening
    case pickTemplate(lists: Bool), editTemplate(String), edit(Item)
    case editProfile, editGoal(String?)
    case length(String), focusStart(FocusStart), focusMore
    var id: String { String(describing: self) }
}
enum SectionTab: String, CaseIterable { case today = "Today", inbox = "Inbox", lists = "Lists", plan = "Plan", track = "Track" }

/// A one-time request for the Plan tab to show a period and day, set by navigation and consumed by PlanScreen.
struct PlanFocus: Equatable {
    let id = UUID()
    let period: PlanPeriod?
    let date: Date?
}

@Observable @MainActor final class Planner {
    let store: DaylightStore
    let searchPublisher = SearchPublisher()
    var publishesSystemData = false
    let reminders = ReminderService()
    let pro: DaylightPro
    private let clock: () -> Date
    var now: Date
    var state = LibraryState() { didSet { changes += 1 } }
    /// Counts what was read into `state`, so a screen that reads more in the background knows when to read again.
    private(set) var changes = 0
    /// How the person arranged the app.
    var prefs = AppPreferences()
    @ObservationIgnored private var sorted: (change: Int, items: [String: Item])?
    @ObservationIgnored private var split: (change: Int, ids: Set<String>)?
    /// Every task that isn't deleted, by its ID.
    var tasksById: [String: Item] {
        if let sorted, sorted.change == changes { return sorted.items }
        let items = Dictionary(state.tasks.lazy.filter { $0.deletedAt == nil }.map { ($0.id, $0) }) { first, _ in first }
        sorted = (changes, items)
        return items
    }
    /// Asked by every row of a list, so it doesn't walk the library each time.
    func hasSteps(_ id: String) -> Bool {
        if let split, split.change == changes { return split.ids.contains(id) }
        let ids = Set(tasksById.values.compactMap(\.parentId))
        split = (changes, ids)
        return ids.contains(id)
    }
    func repeatingParent(_ id: String) -> Item? {
        var next = tasksById[id]?.parentId
        while let parent = next.flatMap({ tasksById[$0] }) {
            if parent.repeatRule != nil { return parent }
            next = parent.parentId
        }
        return nil
    }
    /// How each project was left: what is folded, whether finished steps show, and how far it was scrolled.
    @ObservationIgnored var projects = [String: ProjectPlace]()
    /// Now, next and missed work. Read with the library, never while drawing.
    private(set) var focus = TodayFocus()
    /// The Focus session of this phone. The library doesn't report it, so it is read again whenever it can have changed.
    var session: FocusSession?
    /// A second session that waits for an answer.
    var switching: FocusSwitch?
    var tab: SectionTab = .today
    /// How far each tab was scrolled when it was left.
    @ObservationIgnored var places = [SectionTab: CGFloat]()
    /// Raised when an open tab is tapped again: that tab goes to its top.
    private(set) var restarts = [SectionTab: Int]()
    /// The day Plan lists tasks for; nil while it shows a longer period.
    @ObservationIgnored var planDay: Date?
    /// Tasks whose steps are folded away in an outline.
    var closed = Folds.read() { didSet { Folds.keep(closed, was: oldValue) } }
    var path = [Page]() {
        didSet {
            // A row can be tapped twice before its page covers it.
            if path.count > oldValue.count, path.count > 1, path.last == path[path.count - 2] { path.removeLast() }
        }
    }
    var planFocus: PlanFocus?
    /// Back label for screens opened from more than one place (Archived, Recently Deleted, Templates):
    /// the screen underneath, or else the current tab.
    var backTitle: String { path.dropLast().last?.title ?? tab.rawValue }

    /// Opens the screen an assistant reply names. The shared store has already checked that a list,
    /// task or tracker exists, is public and was shown to the model; one gone since then is skipped.
    func open(_ destination: AssistantProposal.Destination) {
        func go(_ section: SectionTab, _ pages: [Page] = []) { tab = section; path = pages }
        switch destination.screen {
        case "today": go(.today)
        case "inbox": go(.inbox)
        case "lists": go(.lists)
        case "track": go(.track)
        case "plan":
            go(.plan)
            planFocus = PlanFocus(period: PlanPeriod.allCases.first { $0.rawValue.lowercased() == destination.period },
                                  date: destination.date.planDate)
        case "list":
            guard state.folder(destination.id) != nil else { return }
            go(.lists, [.folder(destination.id)])
        case "task":
            guard state.item(destination.id) != nil else { return }
            path = [.item(destination.id)]
        case "tracker": go(.track, [.tracker(destination.id)])
        case "settings": path = [.settings]
        case "trash": path = [.trash]
        case "archive": path = [.archive]
        case "templates": path = [.templates]
        case "tags": path = [.tags]
        case "memory": path = [.memory]
        case "search": path = [.search]
        default: return
        }
    }
    var modal: Modal? { didSet { drafts = [:]; if modal != nil { creating = nil; editing = nil } } }
    var isCapturing: Bool { if case .capture = modal { true } else { false } }
    /// The open New task sheet. Kept while it closes, so it doesn't redraw empty on the way out.
    @ObservationIgnored var creating: Creation?
    /// The open step editor of a template, kept in the same way.
    var editing: TemplateDraft?
    /// An unfinished task about something Private. It is never written, and the lock clears it.
    @ObservationIgnored var unsavedDraft: NewTask?
    /// Open sheets with unsaved changes; true when the draft is, or could be, Private.
    var drafts = [UUID: Bool]()
    var error: String?
    /// The line above the capture bar. `change` is the save it reports, so its Undo reverses that and nothing else;
    /// `task` is a new task the screen in front doesn't show.
    struct Message: Equatable {
        let text: String
        var change: Int64?
        var task: String?
        /// Changes saved together with it, the last of them first. Undo reverses them all.
        var also = [Int64]()
        /// Where the tasks that became ready can be seen.
        var open: Opening?
    }
    struct Opening: Equatable { let label: String; let page: Page }
    var message: Message?
    var toast: String? { message?.text }
    var confirmationOccurrence: String?
    var blockedAction: BlockedAction?
    var toConfirm = [String]()
    var finishing: FinishQuestion?
    var askingUndo = false
    /// A sensitive tracker waits for a yes before it is logged.
    var logQuestion: LogQuestion?
    var selected: Set<String> = []
    var selecting = false
    /// The planned work that a finger holds.
    let drag = BlockDrag()
    /// The block that is dragged to another day of the week.
    var carried: Carried?
    /// The day it is held over. Apart from `carried`, which the system may ask for more than once in a drag.
    var over: String?
    /// The empty hour that was tapped, for the next New task sheet.
    @ObservationIgnored var slot: (day: String, time: String)?
    var lock = PrivateLock()
    var speech = CaptureSpeech()
    let health = TrackHealth()
    /// The name and what was asked about it, and whether the question is open.
    var person = Person()
    var welcoming = false
    /// Off in tests that are not about the question.
    @ObservationIgnored var asksName = true
    /// Something from outside was opened: a reminder, a link, a widget or a share. The question waits for an ordinary open.
    @ObservationIgnored var visited = false
    /// Answers about the whole library: goals and My progress.
    let book = ProgressBook()
    private var waitingOn = [String]()
    private var toastTask: _Concurrency.Task<Void, Never>?
    struct Result: Decodable {
        let ok: Bool
        let error, id: String?
        var unblocked: [ReadyTask]?
        var change: Int64?
        var moved, late, left: Int?
    }
    /// A dependent task whose last open prerequisite was just completed (never a locked Private one).
    struct ReadyTask: Decodable, Equatable { let id, title: String; var readyToStart: Bool? }
    /// Names of the open tasks a refused completion still waits on; empty when the reply doesn't list them.
    static func waitingOn(_ response: String) -> [String] {
        struct Refusal: Decodable { let waitingOn: [String] }
        return ((try? JSONDecoder().decode(Refusal.self, from: Data(response.utf8)))?.waitingOn ?? []).filter { !$0.clean.isEmpty }
    }
    /// Toast for tasks a change just unblocked; it replaces the change's own toast, which Undo still covers.
    static func readyToast(_ ready: [ReadyTask]) -> String? {
        switch ready.count {
        case 0: nil
        case 1: "“\(ready[0].title)” is ready"
        default: "\(ready.count) tasks are ready"
        }
    }
    /// The task that became ready, or the list when there are more.
    static func opening(_ ready: [ReadyTask]) -> Opening? {
        ready.isEmpty ? nil : ready.count == 1 ? Opening(label: "Open", page: .item(ready[0].id)) : Opening(label: "Show", page: .ready(ready.map(\.id)))
    }
    init(path: String, pro: DaylightPro = DaylightPro(), clock: @escaping () -> Date = { .now }) {
        self.pro = pro
        self.clock = clock
        now = clock()
        store = FactoryKt.openStore(path: path)
        reload()
    }
    func reload() {
        now = clock()
        do { state = try JSONDecoder().decode(LibraryState.self, from: Data(store.snapshot().utf8)) }
        catch { self.error = "Unable to read your lists. " + error.localizedDescription }
        readFocus()
        readSession()
        readPerson()
        readPreferences()
    }
    private func readFocus() {
        focus = (try? JSONDecoder().decode(TodayFocus.self, from: Data(store.focus().utf8))) ?? TodayFocus()
    }
    func listen() async {
        for await json in store.observe() {
            if let current = try? JSONDecoder().decode(LibraryState.self,from:Data(json.utf8)), current.unlocked == lock.isUnlocked {
                state = current
                now = clock()
                readFocus()
                readSession()
            } else { reload() }
            reminders.requestRefresh()
            updateSurfaces()
        }
    }
    func parse(_ value: String, list:String? = nil) -> CaptureResult {
        let json = store.parseInList(text:value,listId:list)
        do { return try JSONDecoder().decode(CaptureResult.self, from: Data(json.utf8)) }
        catch {
            // Never log the JSON: it holds task titles. A decode failure must not be silent.
            NSLog("Daylight capture decode failed: %@", String(describing: type(of: error)))
            assertionFailure("Capture decode failed: \(error)")
            return CaptureResult(title: value, deadline: nil, suggestions: [])
        }
    }
    func unlock() async -> Bool {
        guard await lock.unlock() else { return false }
        syncPrivacy()
        return true
    }
    func syncPrivacy() {
        if !lock.isUnlocked && state.unlocked {
            let pages = publicTemplatePages
            // Only a draft known to be public stays open.
            let keep = !drafts.isEmpty && !drafts.values.contains(true)
            if !keep { modal = nil; creating = nil; editing = nil }
            unsavedDraft = nil
            selected.removeAll()
            selecting = false
            slot = nil
            drag.cancel()
            carried = nil
            over = nil
            blockedAction = nil
            finishing = nil
            toConfirm = []
            logQuestion = nil
            // Answers from before something became Private.
            book.forget()
            if !keep || modal != nil { path = pages }
            message = nil
            switching = nil
            projects = [:]
        }
        store.setUnlocked(unlocked: lock.isUnlocked)
        reload()
    }
    @discardableResult
    func send(_ op: String, _ fields: [String: Any] = [:], toast: String? = nil) -> Bool {
        do {
            var payload = fields
            payload["op"] = op
            let data = try JSONSerialization.data(withJSONObject: payload)
            guard let result = receive(store.execute(command: String(decoding: data, as: UTF8.self))) else { return false }
            if op == "logEntry", let id = result.id { writeHealth(id) }
            show(result, toast, task: op == "createTask" ? result.id.flatMap { shows($0) ? nil : $0 } : nil)
            if ["moveTasks","deleteTasks","completeTasks","scheduleTasks","scheduleBlocks","tagTasks"].contains(op) { deselect() }
            return true
        } catch { self.error = error.localizedDescription; return false }
    }
    /// Passes a new entry on to Apple Health, for a tracker that writes there.
    func writeHealth(_ id: String) {
        guard let entry = state.tracking.entries.first(where:{ $0.id == id && $0.source == "manual" }),
              let tracker = state.tracking.item(entry.trackerId),tracker.healthWrite else { return }
        _Concurrency.Task { await health.writeLatest(tracker,model:self,id:id) }
    }
    /// Saves a detailed task, with everything under it, as one change. `view` offers to open it when it is out of sight.
    func create(_ fields: [String: Any], _ message: String, view: Bool) -> Bool {
        guard let data = try? JSONSerialization.data(withJSONObject: fields),
              let result = receive(store.createDetailed(task: String(decoding: data, as: UTF8.self))) else { return false }
        show(result, message, task: view ? result.id.flatMap { shows($0) ? nil : $0 } : nil)
        return true
    }
    /// Saves through a shared call that is not a command, and says what it did. nil when it was refused.
    @discardableResult
    func save(_ message: String?, _ call: (DaylightStore) -> String) -> Result? {
        guard let result = receive(call(store)) else { return nil }
        show(result, message)
        return result
    }
    /// Saves several changes as one step with one Undo. When one is refused, none stays.
    func sendAll(_ op: String, _ all: [[String: Any]], _ message: String) -> Bool {
        var made = [Int64]()
        for fields in all {
            guard let data = try? JSONSerialization.data(withJSONObject: fields.merging(["op": op]) { $1 }),
                  let result = receive(store.execute(command: String(decoding: data, as: UTF8.self))) else {
                for change in made { _ = store.undoChange(change: change) }
                reload()
                return false
            }
            if let change = result.change { made.insert(change, at: 0) }
        }
        show(Message(text: message, change: made.first, also: Array(made.dropFirst())))
        return !made.isEmpty
    }
    /// Reads the answer to a save. nil when it was refused; `error` then says why.
    private func receive(_ response: String) -> Result? {
        guard let result = try? JSONDecoder().decode(Result.self, from: Data(response.utf8)) else {
            error = "Unable to save changes."
            return nil
        }
        guard result.ok else {
            waitingOn = Self.waitingOn(response)
            error = result.error ?? "Unable to save changes."
            return nil
        }
        reload()
        reminders.requestRefresh()
        return result
    }
    private func show(_ result: Result, _ text: String?, task: String? = nil) {
        let ready = result.unblocked ?? []
        show((Self.readyToast(ready) ?? text).map { Message(text: $0, change: result.change, task: ready.isEmpty ? task : nil, open: Self.opening(ready)) })
    }
    func show(_ message: Message?) {
        self.message = message
        toastTask?.cancel()
        guard let message else { return }
        var spoken = AttributedString(message.text)
        spoken.accessibilitySpeechAnnouncementPriority = .high
        AccessibilityNotification.Announcement(spoken).post()
        let wait = Self.messageTime(voiceOver: UIAccessibility.isVoiceOverRunning)
        toastTask = _Concurrency.Task { [weak self] in
            try? await _Concurrency.Task.sleep(for: wait)
            if !_Concurrency.Task.isCancelled { self?.message = nil }
        }
    }
    /// Someone using VoiceOver needs time to hear the message and reach Undo.
    static func messageTime(voiceOver: Bool) -> Duration { .seconds(voiceOver ? 30 : 8) }

    /// Undo on the message: reverses the save it reports, or does nothing and says why.
    func undoMessage() async {
        guard let message, let change = message.change else { return }
        var result: Result?
        for change in [change] + message.also {
            result = receive(store.undoChange(change: change))
            if result == nil, error == "Unlock Private first", await unlock() {
                error = nil
                result = receive(store.undoChange(change: change))
            }
            if result == nil { break }
        }
        show(Message(text: result == nil ? error ?? "Unable to save changes." : "Undone"))
        error = nil
    }
    /// Shaking the phone happens by accident, so it only asks.
    func shake() {
        askingUndo = state.canUndo && modal == nil && toConfirm.isEmpty && finishing == nil && blockedAction == nil
    }
    func didApplyAssistantChanges() {
        reload()
        deselect()
        reminders.requestRefresh()
        updateSurfaces()
        show(Message(text: "Changes applied", change: store.lastChange()?.int64Value))
    }
    /// Opens a tab at the place it was left; the open one goes to its top.
    func select(_ section: SectionTab) {
        if tab == section && path.isEmpty { restarts[section, default: 0] += 1 }
        path = []
        tab = section
        deselect()
    }
    /// Opens the task a message or question is about.
    func view(_ id: String) {
        message = nil
        blockedAction = nil
        path.append(.item(id))
    }
    func follow(_ opening: Opening) {
        message = nil
        path.append(opening.page)
    }
    /// Plans time for the task another one waits for, instead of completing that one.
    func work(on id: String) {
        blockedAction = nil
        modal = .schedule([id])
    }
    /// Whether the screen in front already lists this task.
    func shows(_ id: String) -> Bool {
        guard let item = state.item(id) else { return false }
        func planned(_ day: Date) -> Bool {
            let plan = report(day, day)
            return plan.unscheduled.contains(id) || plan.days.flatMap(\.events).contains { $0.taskId == id }
                && !plan.overdue.contains { $0.taskId == id }
        }
        switch path.last {
        case .item(let open): return item.parentId == open
        case .folder(let list): return item.listId == list
        case .project(let open): return parents(id).contains { $0.id == open }
        case .some: return false
        case nil: break
        }
        switch tab {
        case .today: return planned(now)
        case .inbox: return item.listId == nil && item.parentId == nil
        case .plan: return planDay.map(planned) ?? false
        case .lists, .track: return false
        }
    }
    /// Moves everything that fell behind in one change.
    func catchUp(_ events: [PlanEvent], to date: Date, time: String? = nil) -> Bool {
        var request: [String: Any] = ["date": Dates.day(date), "items": events.map { event in
            var item = ["taskId": event.taskId]
            item["occurrenceId"] = event.occurrenceId
            return item
        }]
        request["time"] = time
        func over() -> Int { report(date, date).days.first?.overBy ?? 0 }
        let before = over()
        guard let data = try? JSONSerialization.data(withJSONObject: request),
              let result = receive(store.catchUp(request: String(decoding: data, as: UTF8.self))) else { return false }
        let after = over(), ids = Set(events.map(\.taskId))
        // The store counts older deadlines. The last date of a repeat can leave older work behind too.
        let left = (result.left ?? 0) + focus.missed.count { $0.occurrenceId != nil && ids.contains($0.taskId) }
        show(result, Self.caughtUp(moved: result.moved ?? 0, late: result.late ?? 0, left: left, over: after > before ? after : 0,
                                   today: Calendar.current.isDate(date, inSameDayAs: now)))
        return true
    }
    static func caughtUp(moved: Int, late: Int, left: Int, over: Int = 0, today: Bool = false) -> String {
        guard moved > 0 else { return "Nothing to move" }
        var parts = ["\(moved) moved"]
        if late > 0 { parts.append(late == 1 ? "1 now ends after its deadline" : "\(late) now end after their deadlines") }
        if over > 0 { parts.append((today ? "Today" : "That day") + " is over by " + over.durationLabel) }
        if left > 0 { parts.append("older misses remain") }
        return parts.joined(separator: " · ")
    }
    /// The deadline of a task. A repeating one has a deadline for each date: `occurrence`, or else its next open date.
    func deadline(_ id: String, occurrence: String? = nil) -> DeadlineState? {
        store.deadline(id: id, occurrenceId: occurrence).flatMap { try? JSONDecoder().decode(DeadlineState.self, from: Data($0.utf8)) }
    }
    /// The work planned for one date of a repeating task. `epochMillis` holds the moment, so the zone isn't needed.
    func blocks(_ id: String, occurrence: String) -> [WorkBlock] {
        (store.occurrence(id: id, occurrenceId: occurrence)?.blocks ?? []).map {
            WorkBlock(id: $0.id, date: $0.date, time: $0.time, durationMin: Int($0.durationMin), days: Int($0.days), epochMillis: $0.epochMillis?.int64Value)
        }
    }
    /// Sets a deadline, or removes it with nil. For a repeating task `scope` is "one", "future" or "all".
    func setDeadline(_ id: String, _ due: Due?, occurrence: String? = nil, scope: String = "all") -> Bool {
        var change: [String: Any] = ["id": id, "scope": scope]
        change["deadline"] = due?.fields
        change["occurrenceId"] = occurrence
        guard let data = try? JSONSerialization.data(withJSONObject: change),
              let result = receive(store.setDeadline(change: String(decoding: data, as: UTF8.self))) else { return false }
        show(result, due == nil ? "Deadline removed" : "Deadline updated")
        return true
    }
    /// A block for `minutes` of work that leaves room before the deadline.
    func suggestWork(before due: Due?, minutes: Int = 30) -> WorkBlock {
        let deadline = due.flatMap { try? JSONSerialization.data(withJSONObject: $0.fields) }.map { String(decoding: $0, as: UTF8.self) }
        let start = try? JSONDecoder().decode(Due.self, from: Data(store.suggestWork(deadline: deadline, minutes: Int32(minutes)).utf8))
        guard let start else { return .new(now.addingTimeInterval(3600)) }
        return WorkBlock(date: start.date, time: start.time, zone: start.zone, durationMin: minutes, epochMillis: start.epochMillis)
    }
    func deselect() { selecting = false; selected = [] }
    func toggle(_ ids: [String], complete: Bool, confirmed: Bool = false, occurrence:String? = nil, overrideBlocked:Bool = false, toast:String? = nil) {
        if complete && !confirmed {
            let repeating = state.repeatingSteps(in: ids)
            if !repeating.isEmpty { finishing = FinishQuestion(ids: ids, names: repeating.map(\.title)); return }
            if ids.contains(where: { !state.children($0).isEmpty && state.item($0)?.done == false }) {
                confirmationOccurrence = occurrence
                toConfirm = ids
                return
            }
        }
        var fields:[String:Any] = ["ids":ids,"done":complete,"overrideBlocked":overrideBlocked]
        fields["occurrenceId"] = occurrence
        if !send("completeTasks",fields,toast:toast ?? ((ids.count > 1 || confirmed || selecting || overrideBlocked) ? "Tasks updated" : complete ? "Task completed" : nil)), error == "Complete anyway?" {
            error = nil
            blockedAction = BlockedAction(ids:ids,occurrence:occurrence,waitingOn:waitingOn)
        }
    }
    /// Completes a project and ends the repeating steps inside it, as one change.
    func finish(_ ids: [String], overrideBlocked: Bool = false) {
        if let result = receive(store.finish(ids: ids, overrideBlocked: overrideBlocked)) {
            show(result, ids.count == 1 ? "Project finished" : "Tasks updated")
            deselect()
        } else if error == "Complete anyway?" {
            error = nil
            blockedAction = BlockedAction(ids: ids, occurrence: nil, waitingOn: waitingOn, finishing: true)
        }
    }
    /// Up to three likely lists for filing a task, best first (shared, offline).
    func suggestLists(_ id: String) -> [ListSuggestion] {
        (try? JSONDecoder().decode([ListSuggestion].self, from: Data(store.suggestLists(taskId: id).utf8))) ?? []
    }
    struct ListSuggestion: Decodable, Identifiable, Equatable { let id, name: String }
    func capture(mic: Bool = false) {
        var list: String?, parent: String?
        if case .folder(let id) = path.last { list = id }
        if case .item(let id) = path.last { list = state.item(id)?.listId; parent = id }
        modal = .capture(list, parent, mic)
    }
    /// New task on a day and time of the timeline.
    func capture(on day: String, at time: String) {
        slot = (day, time)
        modal = .capture(nil, nil, false)
    }
    var theme: ColorScheme? { state.settings.appearance == "dark" ? .dark : state.settings.appearance == "light" ? .light : nil }
    var isArchived: Bool {
        switch path.last {
        case .folder(let id): return state.folder(id)?.archived == true
        case .item(let id): return state.folder(state.item(id)?.listId)?.archived == true
        default: return false
        }
    }
}
