import AppIntents
import Foundation

// Queries never reuse cached display names when resolving a saved Shortcut or widget.
struct DaylightListEntity: AppEntity {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "List"
    static let defaultQuery = DaylightListQuery()
    let id: String
    let name: String
    var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(name)") }
}
struct DaylightListQuery: EntityStringQuery {
    private func available() async throws -> [DaylightListEntity] {
        try await SurfaceBridge.lists().map { DaylightListEntity(id: $0.id, name: $0.title) }
    }
    func entities(for identifiers: [String]) async throws -> [DaylightListEntity] {
        let ids = Set(identifiers)
        return try await available().filter { ids.contains($0.id) }
    }
    func entities(matching string: String) async throws -> [DaylightListEntity] {
        try await available().filter { $0.name.localizedStandardContains(string) }
    }
    func suggestedEntities() async throws -> [DaylightListEntity] { try await available() }
}

struct DaylightTaskEntity: AppEntity {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Task"
    static let defaultQuery = DaylightTaskQuery()
    let id: String
    let name: String
    var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(name)") }
}
struct DaylightTaskQuery: EntityStringQuery {
    private func available() async throws -> [DaylightTaskEntity] {
        try await SurfaceBridge.tasks().map { DaylightTaskEntity(id: $0.id, name: $0.title) }
    }
    func entities(for identifiers: [String]) async throws -> [DaylightTaskEntity] {
        let ids = Set(identifiers)
        return try await available().filter { ids.contains($0.id) }
    }
    func entities(matching string: String) async throws -> [DaylightTaskEntity] {
        try await available().filter { $0.name.localizedStandardContains(string) }
    }
    func suggestedEntities() async throws -> [DaylightTaskEntity] { Array(try await available().prefix(20)) }
}

struct DaylightTrackerEntity: AppEntity {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Tracker"
    static let defaultQuery = DaylightTrackerQuery()
    let id: String
    let name: String
    var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(name)") }
}
struct DaylightTrackerQuery: EntityStringQuery {
    private func available() async throws -> [DaylightTrackerEntity] {
        try await SurfaceBridge.trackers().map { DaylightTrackerEntity(id: $0.id, name: $0.title) }
    }
    func entities(for identifiers: [String]) async throws -> [DaylightTrackerEntity] {
        let ids = Set(identifiers)
        return try await available().filter { ids.contains($0.id) }
    }
    func entities(matching string: String) async throws -> [DaylightTrackerEntity] {
        try await available().filter { $0.name.localizedStandardContains(string) }
    }
    func suggestedEntities() async throws -> [DaylightTrackerEntity] { try await available() }
}

struct QuickLogEntity: AppEntity {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Count or Yes tracker"
    static let defaultQuery = QuickLogQuery()
    let id: String
    let name: String
    var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(name)") }
}
struct QuickLogQuery: EntityStringQuery {
    private func available() async throws -> [QuickLogEntity] {
        try await SurfaceBridge.trackers().filter(\.quick).map { QuickLogEntity(id: $0.id, name: $0.title) }
    }
    func entities(for identifiers: [String]) async throws -> [QuickLogEntity] {
        let ids = Set(identifiers)
        return try await available().filter { ids.contains($0.id) }
    }
    func entities(matching string: String) async throws -> [QuickLogEntity] {
        try await available().filter { $0.name.localizedStandardContains(string) }
    }
    func suggestedEntities() async throws -> [QuickLogEntity] { try await available() }
}

struct AddDaylightTask: AppIntent {
    static let title: LocalizedStringResource = "Add task"
    static let description = IntentDescription("Save a task in Inbox or a chosen list, with an optional deadline.")
    @Parameter(title: "Title") var taskTitle: String
    @Parameter(title: "List") var list: DaylightListEntity?
    @Parameter(title: "Deadline") var deadline: Date?
    @Parameter(title: "Date only", default: false) var allDay: Bool
    static var parameterSummary: some ParameterSummary {
        Summary("Add \(\.$taskTitle) to \(\.$list)") { \.$deadline; \.$allDay }
    }
    func perform() async throws -> some IntentResult & ProvidesDialog {
        try await SurfaceBridge.add(title: taskTitle, list: list?.id, deadline: deadline, allDay: allDay)
        return .result(dialog: "Task added.")
    }
}

struct CompleteDaylightTask: AppIntent {
    static let title: LocalizedStringResource = "Complete task"
    static let description = IntentDescription("Complete a task with its steps, or the current occurrence of a repeating task.")
    @Parameter(title: "Task") var task: DaylightTaskEntity
    static var parameterSummary: some ParameterSummary { Summary("Complete \(\.$task)") }
    func perform() async throws -> some IntentResult & ProvidesDialog {
        try await SurfaceBridge.complete(id: task.id)
        return .result(dialog: "Task completed.")
    }
}

struct LogDaylightTracker: AppIntent {
    static let title: LocalizedStringResource = "Log tracker entry"
    static let description = IntentDescription("Log a count or mark a Yes/No tracker Yes.")
    @Parameter(title: "Tracker") var tracker: QuickLogEntity
    @Parameter(title: "Count", default: 1, inclusiveRange: (1, 1_000_000)) var count: Int
    static var parameterSummary: some ParameterSummary { Summary("Log \(\.$tracker)") { \.$count } }
    func perform() async throws -> some IntentResult & ProvidesDialog {
        try await SurfaceBridge.log(id: tracker.id, amount: count)
        return .result(dialog: "Entry logged.")
    }
}

struct OpenDaylightToday: AppIntent {
    static let title: LocalizedStringResource = "Open Today"
    static let openAppWhenRun = true
    func perform() async throws -> some IntentResult {
        await SurfaceBridge.route("today")
        return .result()
    }
}

struct OpenDaylightCapture: AppIntent {
    static let title: LocalizedStringResource = "Open Quick capture"
    static let openAppWhenRun = true
    func perform() async throws -> some IntentResult {
        await SurfaceBridge.route("capture")
        return .result()
    }
}

/// A widget checkbox completes the occurrence displayed when the widget was rendered.
struct CompleteWidgetItem: AppIntent {
    static let title: LocalizedStringResource = "Mark complete"
    static let isDiscoverable = false
    @Parameter(title: "Task ID") var taskID: String
    @Parameter(title: "Occurrence ID") var occurrenceID: String?
    init() {}
    init(item: TodayItem) {
        taskID = item.taskID
        occurrenceID = item.occurrenceID
    }
    func perform() async throws -> some IntentResult {
        do { try await SurfaceBridge.complete(id: taskID, occurrenceID: occurrenceID) }
        catch SurfaceError.waiting { await SurfaceBridge.route("task/" + taskID) }
        return .result()
    }
}

struct LogWidgetTracker: AppIntent {
    static let title: LocalizedStringResource = "Quick log"
    static let isDiscoverable = false
    @Parameter(title: "Tracker ID") var trackerID: String
    init() {}
    init(id: String) { trackerID = id }
    func perform() async throws -> some IntentResult {
        try await SurfaceBridge.log(id: trackerID)
        return .result()
    }
}

@available(iOS 18.0, *)
enum DaylightControlDestination: String, AppEnum {
    case capture
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Daylight destination"
    static let caseDisplayRepresentations: [Self: DisplayRepresentation] = [.capture: "Quick capture"]
}
@available(iOS 18.0, *)
struct OpenCaptureControl: OpenIntent {
    static let title: LocalizedStringResource = "Quick capture"
    static let isDiscoverable = false
    @Parameter(title: "Destination", default: .capture) var target: DaylightControlDestination
    func perform() async throws -> some IntentResult {
        await SurfaceBridge.route("capture")
        return .result()
    }
}

#if !DAYLIGHT_WIDGET
struct DaylightShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: AddDaylightTask(), phrases: ["Add a task in \(.applicationName)"],
                    shortTitle: "Add task", systemImageName: "plus.circle")
        AppShortcut(intent: CompleteDaylightTask(), phrases: ["Complete a task in \(.applicationName)"],
                    shortTitle: "Complete task", systemImageName: "checkmark.circle")
        AppShortcut(intent: LogDaylightTracker(), phrases: ["Log a tracker in \(.applicationName)"],
                    shortTitle: "Log tracker entry", systemImageName: "chart.xyaxis.line")
        AppShortcut(intent: OpenDaylightToday(), phrases: ["Show today in \(.applicationName)"],
                    shortTitle: "Today", systemImageName: "sun.max")
        AppShortcut(intent: OpenDaylightCapture(), phrases: ["Quick capture in \(.applicationName)"],
                    shortTitle: "Quick capture", systemImageName: "square.and.pencil")
    }
}
#endif
