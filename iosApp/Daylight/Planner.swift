import SwiftUI
import DaylightShared

/// The assistant request limit, counted as Unicode code points. It follows the hosted model the store is set to
/// (300 characters for the small model, 1,000 for the large one).
enum AssistantRequestLimit {
    static func max(_ store: DaylightStore) -> Int { Int(store.assistantModel.requestLimit) }
    static func length(_ text: String) -> Int { Int(AssistantLimitKt.assistantRequestLength(text: text)) }
    static func clamp(_ text: String, limit: Int) -> String { AssistantLimitKt.assistantClampRequest(text: text, limit: Int32(limit)) }
}

/// The hosted assistant ("Daylight server"). Its address and closed-beta key come from the build settings
/// (Config.xcconfig defaults, overridden by the uncommitted Local.xcconfig) through Info.plist. Without a beta key
/// the server is not configured and every request is answered on this device.
@MainActor @Observable final class AssistantHost {
    /// What a request produced: the preview JSON the window renders, who answered ("server" or "device") and an
    /// optional short line to show with it.
    struct Reply: Sendable {
        let preview, source: String
        let notice: String?
        var fromDevice: Bool { source == AssistantClient.companion.DEVICE }
    }
    typealias Tier = AssistantTier

    /// Hands the Kotlin client (and the tier, a Kotlin enum) to a background thread. The client blocks and is
    /// meant to be called off the main thread, one call at a time; [run] keeps calls in a single line.
    private final class Call: @unchecked Sendable {
        let client: AssistantClient
        let tier: AssistantTier
        init(_ client: AssistantClient, _ tier: AssistantTier) { self.client = client; self.tier = tier }
    }

    @ObservationIgnored private let store: DaylightStore
    @ObservationIgnored private let client: AssistantClient?
    @ObservationIgnored private var tail: _Concurrency.Task<Void, Never>?
    private(set) var tier: AssistantTier
    private(set) var consent: Bool
    private(set) var noticeShown: Bool
    /// Whether the server said it serves Think at the last check. False until then, offline or without consent.
    private(set) var thinkAvailable = false

    static let tiers = AssistantTier.allCases
    var configured: Bool { client != nil }
    /// The one-time "what is sent" notice is due before the first request that could reach the server.
    var needsNotice: Bool { configured && !noticeShown }
    /// Flash can always answer (on this device when the server can't); Think only when the server serves it.
    func isAvailable(_ tier: AssistantTier) -> Bool { tier == .flash || (configured && consent && thinkAvailable) }
    var requestLimit: Int { Int(tier.model.requestLimit) }

    init(store: DaylightStore, info: [String: Any] = Bundle.main.infoDictionary ?? [:]) {
        self.store = store
        client = Self.configuration(info).map { store.assistantClient(config: $0) }
        tier = store.assistantTier
        consent = store.assistantServerConsent
        noticeShown = store.assistantServerNoticeShown
        // The request field follows the saved option from the first launch on.
        store.assistantModel = tier.model
    }

    /// The server from Info.plist, or nil when there is no beta key (or the build settings were never filled in).
    static func configuration(_ info: [String: Any]) -> AssistantServerConfig? {
        func value(_ key: String) -> String {
            let raw = (info[key] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            return raw.hasPrefix("$(") ? "" : raw
        }
        let url = value("DaylightAssistantURL"), key = value("DaylightAssistantBetaKey")
        guard !key.isEmpty, let parsed = URL(string: url), ["http", "https"].contains(parsed.scheme ?? "") else { return nil }
        let version = info["CFBundleShortVersionString"] as? String ?? "1.0"
        return AssistantServerConfig(baseUrl: url, betaKey: key, platform: "ios", appVersion: version)
    }

    func select(_ tier: AssistantTier) {
        guard isAvailable(tier) || tier == self.tier else { return }
        store.assistantTier = tier
        self.tier = tier
    }

    /// "Use Daylight server". Choosing either way also settles the one-time notice.
    func setConsent(_ on: Bool) {
        store.assistantServerConsent = on
        store.assistantServerNoticeShown = true
        consent = on
        noticeShown = true
        if !on { thinkAvailable = false }
    }

    /// Asks the server which options it serves. Quiet when it can't be asked.
    func refresh() async {
        guard let client, consent else { thinkAvailable = false; return }
        thinkAvailable = await run(Call(client, .think)) { $0.client.models().isAvailable(tier: $0.tier) }
    }

    func answer(_ request: String) async -> Reply {
        guard let client else {
            return Reply(preview: store.assistantPreview(request: request), source: AssistantClient.companion.DEVICE, notice: nil)
        }
        return await run(Call(client, tier)) { call in
            let result = call.client.ask(request: request, tier: call.tier) { _ in }
            return Reply(preview: result.preview, source: result.source, notice: result.notice)
        }
    }

    /// Runs [work] off the main thread after every earlier call has finished.
    private func run<T: Sendable>(_ call: Call, _ work: @escaping @Sendable (Call) -> T) async -> T {
        let previous = tail
        let task = _Concurrency.Task.detached(priority: .userInitiated) { () -> T in
            await previous?.value
            return work(call)
        }
        tail = _Concurrency.Task { _ = await task.value }
        return await task.value
    }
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
            localDate.formatted(.dateTime.weekday(.abbreviated).month(.abbreviated).day())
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
struct CaptureResult: Decodable { var alerts = [TaskReminder](); let title: String; let deadline: Due?; var suggestions: [Suggestion]; var block: WorkBlock?; var repeatRule: RepeatRule? }
struct DisplayOptions: Decodable {
    var alertDefaults = DefaultReminders()
    var capacity = [120,360,360,360,360,360,120], pauseLearning = false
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
    case folder(String), item(String), settings, trash, search, templates, archive, memory, capacity, tags
}
enum Modal: Identifiable {
    case trackStart, trackEdit(Tracker), trackLog(LogContext)
    case capture(String?, String?, Bool), folder(String?), schedule([String]), move([String]), tags([String])
    case deadline([String]), block(String,WorkBlock,String?), repeatTask(String), links(String,Bool)
    case postpone(PlanEvent), memory(Suggestion)
    case template(Recipe), pickTemplate, edit(Item)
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
    /// The hosted assistant and its device-only settings (option, "Use Daylight server").
    let assistant: AssistantHost
    let searchPublisher = SearchPublisher()
    var publishesSystemData = false
    let reminders = ReminderService()
    let pro: DaylightPro
    private let clock: () -> Date
    var now: Date
    var state = LibraryState()
    var tab: SectionTab = .today
    var path = [Page]()
    var planFocus: PlanFocus?
    /// Back label for screens opened from more than one place (Archived, Recently Deleted, Templates):
    /// the screen underneath, Settings when it sits on the stack, otherwise the current tab.
    var backTitle: String { path.dropLast().last == .settings ? "Settings" : tab.rawValue }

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
    var modal: Modal? { didSet { drafts = [:] } }
    /// Open sheets with unsaved changes; true when the draft is, or could be, Private.
    var drafts = [UUID: Bool]()
    var error: String?
    var toast: String?
    var confirmationOccurrence: String?
    var blockedAction: BlockedAction?
    var toConfirm = [String]()
    var selected: Set<String> = []
    var selecting = false
    var lock = PrivateLock()
    var speech = CaptureSpeech()
    let health = TrackHealth()
    private var waitingOn = [String]()
    private var toastTask: _Concurrency.Task<Void, Never>?
    struct Result: Decodable { let ok: Bool; let error, id: String?; var unblocked: [ReadyTask]? }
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
    init(path: String, pro: DaylightPro = DaylightPro(), clock: @escaping () -> Date = { .now }) {
        self.pro = pro
        self.clock = clock
        now = clock()
        store = FactoryKt.openStore(path: path)
        assistant = AssistantHost(store: store)
        reload()
    }
    func reload() {
        now = clock()
        do { state = try JSONDecoder().decode(LibraryState.self, from: Data(store.snapshot().utf8)) }
        catch { self.error = "Unable to read your lists. " + error.localizedDescription }
    }
    func listen() async {
        for await json in store.observe() {
            if let current = try? JSONDecoder().decode(LibraryState.self,from:Data(json.utf8)), current.unlocked == lock.isUnlocked {
                state = current
                now = clock()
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
            // Only a draft known to be public stays open.
            let keep = !drafts.isEmpty && !drafts.values.contains(true)
            if !keep { modal = nil }
            selected.removeAll()
            selecting = false
            blockedAction = nil
            toConfirm = []
            if !keep || modal != nil { path = [] }
            toast = nil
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
            let response = store.execute(command: String(decoding: data, as: UTF8.self))
            let result = try JSONDecoder().decode(Result.self, from: Data(response.utf8))
            guard result.ok else { waitingOn = Self.waitingOn(response); error = result.error ?? "Unable to save changes."; return false }
            reload()
            if op == "logEntry", let id = result.id,
               let entry = state.tracking.entries.first(where:{ $0.id == id && $0.source == "manual" }),
               let tracker = state.tracking.item(entry.trackerId),tracker.healthWrite {
                _Concurrency.Task { await health.writeLatest(tracker,model:self,id:id) }
            }
            reminders.requestRefresh()
            showToast(Self.readyToast(result.unblocked ?? []) ?? toast)
            if ["moveTasks","deleteTasks","completeTasks","scheduleTasks","scheduleBlocks","tagTasks"].contains(op) { deselect() }
            return true
        } catch { self.error = error.localizedDescription; return false }
    }
    private func showToast(_ toast: String?) {
        self.toast = toast
        toastTask?.cancel()
        if toast != nil {
            toastTask = _Concurrency.Task { [weak self] in
                try? await _Concurrency.Task.sleep(for: .seconds(5))
                if !_Concurrency.Task.isCancelled { self?.toast = nil }
            }
        }
    }
    func didApplyAssistantChanges() {
        reload()
        deselect()
        reminders.requestRefresh()
        updateSurfaces()
        showToast("Changes applied")
    }
    func deselect() { selecting = false; selected = [] }
    func toggle(_ ids: [String], complete: Bool, confirmed: Bool = false, occurrence:String? = nil, overrideBlocked:Bool = false) {
        if complete && !confirmed && ids.contains(where: { !state.children($0).isEmpty && state.item($0)?.done == false }) {
            confirmationOccurrence = occurrence
            toConfirm = ids
            return
        }
        var fields:[String:Any] = ["ids":ids,"done":complete,"overrideBlocked":overrideBlocked]
        fields["occurrenceId"] = occurrence
        if !send("completeTasks",fields,toast:(ids.count > 1 || confirmed || selecting || overrideBlocked) ? "Tasks updated" : complete ? "Task completed" : nil), error == "Complete anyway?" {
            error = nil
            blockedAction = BlockedAction(ids:ids,occurrence:occurrence,waitingOn:waitingOn)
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
    var theme: ColorScheme? { state.settings.appearance == "dark" ? .dark : state.settings.appearance == "light" ? .light : nil }
    var isArchived: Bool {
        switch path.last {
        case .folder(let id): return state.folder(id)?.archived == true
        case .item(let id): return state.folder(state.item(id)?.listId)?.archived == true
        default: return false
        }
    }
}
