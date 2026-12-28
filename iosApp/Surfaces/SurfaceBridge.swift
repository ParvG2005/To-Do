import Foundation
import WidgetKit
import class DaylightShared.DaylightStore
import class DaylightShared.FactoryKt

enum SurfaceError: LocalizedError {
    case unavailable, missing, invalid, saveFailed
    case waiting(task: String, on: [String])
    var errorDescription: String? {
        switch self {
        case .unavailable: "Open Daylight to finish setting up this device."
        case .missing: "That item is no longer available."
        case .invalid: "Check the task title or tracker value and try again."
        case .saveFailed: "Daylight couldn’t save that change."
        case let .waiting(task, others):
            "“\(task)” still waits on " + (others.count == 1 ? "“\(others[0])”." : others.isEmpty ? "another task." : "“\(others[0])” and \(others.count - 1) more.")
        }
    }
}

struct PublicItem: Sendable, Identifiable {
    let id, title: String
}
struct PublicTracker: Sendable, Identifiable {
    let id, title: String
    let value: Double
    let target: Double?
    let color: String
    let quickField: String?
    let isCount: Bool
    var quick: Bool { quickField != nil }
    var fraction: Double {
        guard let target, target > 0 else { return value > 0 ? 1 : 0 }
        return max(0, min(1, value / target))
    }
    var label: String {
        let format = FloatingPointFormatStyle<Double>.number.precision(.fractionLength(0...1))
        return value.formatted(format) + (target.map { "/" + $0.formatted(format) } ?? "")
    }
}
struct TodayItem: Identifiable, Sendable {
    let taskID, title, time: String
    let occurrenceID: String?
    let minutes: Int
    /// An open task has to be done first, so ticking this one opens it instead.
    var waiting = false
    var id: String { occurrenceID ?? taskID }
}
struct SurfaceDay: Sendable {
    let appearance: String
    let items: [TodayItem]
    /// `completed` of `total` is what My progress says about today: what was never planned for today is in neither.
    /// `remaining` is everything still open in the list, overdue work included.
    let completed, total, remaining, privateCount: Int
    var fraction: Double { total > 0 ? Double(completed) / Double(total) : 0 }
    static let empty = SurfaceDay(appearance: "system", items: [], completed: 0, total: 0, remaining: 0, privateCount: 0)
}

// These decoding projections deliberately omit notes, histories, tracker values, links and tags.
private struct SurfaceSnapshot: Decodable {
    struct Folder: Decodable {
        let id, name: String
        let archived, isPrivate: Bool
        let deletedAt: Int64?
    }
    struct Item: Decodable {
        let id, title: String
        let listId: String?
        let done: Bool
        let deletedAt: Int64?
    }
    struct Tracking: Decodable {
        struct Tracker: Decodable {
            struct Field: Decodable { let id, type: String; let required, hidden: Bool }
            struct Goal: Decodable { let target: Double }
            let id, name, color: String
            let fields: [Field]
            let isPrivate, archived: Bool
            let deletedAt: Int64?
            let goal: Goal?
        }
        struct Progress: Decodable { let trackerId: String; let total: Double; let todayCount: Int }
        let trackers: [Tracker]
        let progress: [Progress]
    }
    struct Settings: Decodable { let appearance, timeFormat: String }
    let settings: Settings
    let lists: [Folder]
    let tasks: [Item]
    let tracking: Tracking

    var publicLists: [PublicItem] {
        lists.compactMap { item in
            guard !item.isPrivate, !item.archived, item.deletedAt == nil else { return nil }
            return PublicItem(id: item.id, title: item.name)
        }
    }
    var publicTasks: [Item] {
        let folders = Set(publicLists.map(\.id))
        return tasks.filter { $0.deletedAt == nil && ($0.listId.map(folders.contains) ?? true) }
    }
    var publicTrackers: [PublicTracker] {
        let progress = Dictionary(uniqueKeysWithValues: tracking.progress.map { ($0.trackerId, $0) })
        return tracking.trackers.compactMap { tracker in
            guard !tracker.isPrivate, !tracker.archived, tracker.deletedAt == nil else { return nil }
            let fields = tracker.fields.filter { !$0.hidden && $0.required && $0.type != "derived" }
            let quick = fields.count == 1 && ["yesNo", "count"].contains(fields[0].type) ? fields[0] : nil
            let stats = progress[tracker.id]
            let value = tracker.goal == nil ? Double(stats?.todayCount ?? 0) : stats?.total ?? 0
            return PublicTracker(id: tracker.id, title: tracker.name, value: value, target: tracker.goal?.target,
                                 color: tracker.color, quickField: quick?.id, isCount: quick?.type == "count")
        }
    }
}

private struct SurfacePlan: Decodable {
    struct Day: Decodable { let events: [Event]; let privateCount: Int }
    struct Event: Decodable {
        struct Start: Decodable { let time: String?; let epochMillis: Int64? }
        let taskId: String
        let occurrenceId: String?
        let done: Bool
        let start: Start
        let minutes: Int
        let blockedBy: [String]
    }
    let days: [Day]
    let overdue: [Event]
}

@MainActor
enum SurfaceBridge {
    static var didMutate: (() async -> Void)?
    static var open: ((URL) -> Void)?
    static var databasePath: String? { didSet { cached = nil } }
    private static var cached: DaylightStore?
    private static var group: String? { Bundle.main.object(forInfoDictionaryKey: "DaylightGroup") as? String }
    private static var defaults: UserDefaults { group.flatMap(UserDefaults.init(suiteName:)) ?? .standard }
    private static let routeKey = "Daylight.pendingSurfaceRoute"

    static func route(_ destination: String) {
        guard let url = URL(string: "daylight://" + destination) else { return }
        if let open { open(url) }
        else { defaults.set(url.absoluteString, forKey: routeKey) }
    }

    static func takeRoute() -> URL? {
        guard let value = defaults.string(forKey: routeKey) else { return nil }
        defaults.removeObject(forKey: routeKey)
        return URL(string: value)
    }

    // Use a separate, permanently locked store even when the app's own store is unlocked.
    static func store() throws -> DaylightStore {
        if let cached { return cached }
        let shared = group.flatMap { FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: $0) }
        guard let path = databasePath ?? shared?.appending(path: "Daylight.sqlite").path else { throw SurfaceError.unavailable }
        let value = FactoryKt.openStore(path: path)
        value.setUnlocked(unlocked: false)
        cached = value
        return value
    }

    /// The Focus session, read and changed through the locked store.
    static func focus<T>(_ use: (DaylightStore) throws -> T) throws -> T { try use(store()) }

    private static func snapshot() throws -> SurfaceSnapshot {
        let raw = try store().snapshot()
        return try JSONDecoder().decode(SurfaceSnapshot.self, from: Data(raw.utf8))
    }
    static func look() throws -> (appearance: String, timeFormat: String) {
        let settings = try snapshot().settings
        return (settings.appearance, settings.timeFormat)
    }
    static func lists() throws -> [PublicItem] { try snapshot().publicLists }
    static func tasks() throws -> [PublicItem] {
        try snapshot().publicTasks.filter { !$0.done }.map { PublicItem(id: $0.id, title: $0.title) }
    }
    static func trackers() throws -> [PublicTracker] { try snapshot().publicTrackers }
    static func tracker(id: String?) throws -> (PublicTracker?, String) {
        let data = try snapshot()
        let selected = id.map { id in data.publicTrackers.first { $0.id == id } } ?? data.publicTrackers.first
        return (selected, data.settings.appearance)
    }
    static func day(_ date: Date) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.calendar = Calendar(identifier: .gregorian)
        f.dateFormat = "yyyy-MM-dd"
        return f.string(from: date)
    }
    static func today(at date: Date) throws -> SurfaceDay {
        let data = try snapshot()
        let key = day(date)
        let raw = try store().plan(start: key, end: key, listId: nil, tag: nil)
        let plan = try JSONDecoder().decode(SurfacePlan.self, from: Data(raw.utf8))
        guard let today = plan.days.first else { return .empty }
        let counted = try store().progress(request: #"{"period":"day","date":"\#(key)"}"#)
        let progress = try JSONDecoder().decode(SurfaceProgress.self, from: Data(counted.utf8)).progress?.current
        let titles = Dictionary(uniqueKeysWithValues: data.publicTasks.map { ($0.id, $0.title) })
        let format = DateFormatter()
        switch data.settings.timeFormat {
        case "24": format.dateFormat = "HH:mm"
        case "12": format.dateFormat = "h:mm a"
        default: format.timeStyle = .short
        }
        format.locale = Locale.current
        var seen = Set<String>()
        var items = [TodayItem]()
        for event in plan.overdue + today.events {
            guard let title = titles[event.taskId], seen.insert(event.occurrenceId ?? event.taskId).inserted else { continue }
            if event.done { continue }
            let time = event.start.epochMillis.map { millis in
                format.string(from: Date(timeIntervalSince1970: Double(millis) / 1000))
                    .replacingOccurrences(of: ":00 ", with: " ")
                    .replacingOccurrences(of: ":00\u{202F}", with: " ")
            } ?? event.start.time ?? "All day"
            items.append(TodayItem(taskID: event.taskId, title: title, time: time,
                                   occurrenceID: event.occurrenceId, minutes: event.minutes,
                                   waiting: !event.blockedBy.isEmpty))
        }
        return SurfaceDay(appearance: data.settings.appearance, items: Array(items.prefix(3)), completed: progress?.done.count ?? 0,
                          total: progress?.planned.count ?? 0, remaining: items.count, privateCount: today.privateCount)
    }
    private struct SurfaceProgress: Decodable {
        struct Report: Decodable { let current: Day }
        struct Day: Decodable { let planned, done: [String] }
        var progress: Report?
    }

    private struct Response: Decodable { let ok: Bool; let id, error: String?; let waitingOn: [String]? }
    @discardableResult
    private static func commit(_ operation: String, _ fields: [String: Any]) async throws -> String? {
        var body = fields
        body["op"] = operation
        let db = try store()
        let encoded = try JSONSerialization.data(withJSONObject: body)
        let result = db.execute(command: String(decoding: encoded, as: UTF8.self))
        let response = try JSONDecoder().decode(Response.self, from: Data(result.utf8))
        if response.error == "Complete anyway?" {
            let id = (fields["ids"] as? [String])?.first
            let title = try snapshot().publicTasks.first { $0.id == id }?.title
            throw SurfaceError.waiting(task: title ?? "This task", on: (response.waitingOn ?? []).filter { !$0.isEmpty })
        }
        guard response.ok else { throw SurfaceError.saveFailed }
        WidgetCenter.shared.reloadAllTimelines()
        if let didMutate { await didMutate() }
        else { await SurfaceReminders.refresh(store: db) }
        return response.id
    }

    static func add(title: String, list: String?, deadline: Date?, allDay: Bool) async throws {
        let cleaned = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleaned.isEmpty else { throw SurfaceError.invalid }
        if let list, try !lists().contains(where: { $0.id == list }) { throw SurfaceError.missing }
        var fields: [String: Any] = ["title": cleaned]
        fields["listId"] = list
        if let deadline {
            var due = ["date": day(deadline)]
            if !allDay {
                let local = Calendar.autoupdatingCurrent.dateComponents([.hour, .minute], from: deadline)
                due["time"] = String(format: "%02d:%02d", local.hour ?? 0, local.minute ?? 0)
                due["zone"] = TimeZone.autoupdatingCurrent.identifier
            }
            fields["deadline"] = due
        } else {
            let raw = try store().parseInList(text: cleaned, listId: list)
            if let parsed = try JSONSerialization.jsonObject(with: Data(raw.utf8)) as? [String: Any] {
                for key in ["title", "deadline", "block", "repeatRule"] where !(parsed[key] is NSNull) { fields[key] = parsed[key] }
                if let alerts = parsed["alerts"] as? [[String: Any]], !alerts.isEmpty { fields["alerts"] = alerts }
            }
        }
        try await commit("createTask", fields)
    }
    static func complete(id: String, occurrenceID: String? = nil) async throws {
        guard try snapshot().publicTasks.contains(where: { $0.id == id }) else { throw SurfaceError.missing }
        var fields: [String: Any] = ["ids": [id], "done": true]
        fields["occurrenceId"] = occurrenceID
        do { try await commit("completeTasks", fields) } catch let error as SurfaceError {
            // The widget drew this task before it had to wait. Show it as it is now.
            if case .waiting = error { WidgetCenter.shared.reloadAllTimelines() }
            throw error
        }
    }
    static func log(id: String, amount: Int = 1) async throws {
        guard let tracker = try trackers().first(where: { $0.id == id }), let key = tracker.quickField else {
            throw SurfaceError.missing
        }
        guard amount > 0 else { throw SurfaceError.invalid }
        let value = tracker.isCount ? String(amount) : "true"
        try await commit("logEntry", ["trackerId": id, "values": [["fieldId": key, "value": value]]])
    }
}
