import SwiftUI
import class DaylightShared.DaylightStore

/// How the person arranged the app, with the defaults filled in by the shared store.
struct AppPreferences: Decodable, Equatable {
    struct Section: Decodable, Equatable, Identifiable { var id: String; var collapsed: Bool? }
    struct Hours: Codable, Equatable { var start, end: String }
    struct Daily: Codable, Equatable { var morning = false, evening = false }
    var openingTab = "today", sections = usualSections.map { Section(id: $0) }
    var sleepHours: Hours?
    var weekday = Daily(), weekend = Daily()
    /// The routine for the day it is.
    var today = Daily()
    var swipeRight = "file", swipeLeft = "schedule", density = "comfortable"

    static let usualSections = ["next", "routine", "overdue", "missed", "allDay", "timeline", "unscheduled"]
    static let sectionNames = ["next": "Now and next", "routine": "Routines", "overdue": "Overdue", "missed": "Missed work",
                               "allDay": "All day", "timeline": "Timeline", "unscheduled": "Unscheduled"]
    /// The first and last hour of a day between two nights. Whoever goes to bed after midnight, or sleeps by day, sees the day to its end.
    var awake: (start: Int, end: Int)? {
        guard let sleep = sleepHours, let up = sleep.end.minutes, let bed = sleep.start.minutes else { return nil }
        return (up / 60, bed > up ? (bed + 59) / 60 : 24)
    }
}
private extension String {
    /// "07:30" as minutes of the day.
    var minutes: Int? {
        let parts = split(separator: ":").compactMap { Int($0) }
        return parts.count >= 2 ? parts[0] * 60 + parts[1] : nil
    }
}

/// What a swipe over a row of Inbox does.
enum Swipe: String, CaseIterable {
    case complete, file, schedule, delete, none
    var name: String { self == .none ? "Nothing" : rawValue.capitalized }
    var note: String {
        switch self {
        case .complete: "Completes the task, or reopens it."
        case .file: "Opens the lists, to choose where the task belongs."
        case .schedule: "Opens the day, to choose a time for the task."
        case .delete: "Moves the task to Recently Deleted. You can undo it."
        case .none: "The row stays where it is."
        }
    }
    var icon: String {
        switch self {
        case .complete: "checkmark"
        case .file: "folder"
        case .schedule: "calendar"
        case .delete: "trash"
        case .none: "minus"
        }
    }
    var tint: Color {
        switch self {
        case .file: .action
        case .delete: .signal
        default: .moss
        }
    }
}
extension AppPreferences {
    var right: Swipe { Swipe(rawValue: swipeRight) ?? .file }
    var left: Swipe { Swipe(rawValue: swipeLeft) ?? .schedule }
    /// "Swipe right to file · Left to schedule", or nil when neither does anything.
    var swipeHint: String? {
        let ways = [("right", right), ("left", left)].filter { $0.1 != .none }.map { "\($0.0) to \($0.1.name.lowercased())" }
        guard let first = ways.first else { return nil }
        return (["Swipe " + first] + ways.dropFirst().map { $0.prefix(1).uppercased() + $0.dropFirst() }).joined(separator: " · ")
    }
}

extension Planner {
    /// Rows with less room around them. Their targets stay 44 points.
    var compact: Bool { prefs.density == "compact" }

    func readPreferences() {
        struct Answer: Decodable { let preferences: AppPreferences }
        if let answer = try? JSONDecoder().decode(Answer.self, from: Data(store.appPreferences().utf8)), answer.preferences != prefs { prefs = answer.preferences }
    }
    /// Saves what is given and leaves the rest. NSNull goes back to the default.
    @discardableResult func prefer(_ message: String?, _ changes: [String: Any]) -> Bool {
        save(message) { $0.saveAppPreferences(changes: Self.text(changes)) } != nil
    }
    private static func text(_ changes: [String: Any]) -> String {
        (try? JSONSerialization.data(withJSONObject: changes)).map { String(decoding: $0, as: UTF8.self) } ?? "{}"
    }

    // MARK: Folded sections of Today

    nonisolated static let oldFolds = ["overdue": "today.overdue.expanded", "missed": "today.missed.expanded"]
    /// Whether the person folded this section, or nil while they left that to the app.
    func folded(_ section: String) -> Bool? {
        if let chosen = prefs.sections.first(where: { $0.id == section })?.collapsed { return chosen }
        guard let key = Self.oldFolds[section] else { return nil }
        let before = UserDefaults.standard.integer(forKey: key)
        return before == 0 ? nil : before == 2
    }
    /// Belongs to this phone, so it is no change to undo.
    func fold(_ section: String, _ folded: Bool?) {
        // Nothing else depends on it, so the library is not read again and the tap answers at once.
        guard store.saveAppPreferences(changes: Self.text(["collapsed": [section: folded.map { $0 as Any } ?? NSNull()]])).contains("\"ok\":true") else {
            error = "Unable to save changes."
            return
        }
        readPreferences()
        guard let key = Self.oldFolds[section] else { return }
        // The older choice would come back once this one is cleared.
        UserDefaults.standard.removeObject(forKey: key)
    }

    // MARK: Routines

    /// The routines were once a setting of the phone, for every day. They move over the first time this version opens.
    func adoptOldRoutines(_ old: UserDefaults = .standard) {
        let keys = [Routine.morning, Routine.evening]
        guard keys.contains(where: { old.object(forKey: $0) != nil }) else { return }
        let was = AppPreferences.Daily(morning: old.bool(forKey: keys[0]), evening: old.bool(forKey: keys[1]))
        func joined(_ now: AppPreferences.Daily) -> [String: Bool] { ["morning": now.morning || was.morning, "evening": now.evening || was.evening] }
        if was.morning || was.evening {
            guard store.saveAppPreferences(changes: Self.text(["weekday": joined(prefs.weekday), "weekend": joined(prefs.weekend)])).contains("\"ok\":true") else { return }
        }
        keys.forEach { old.removeObject(forKey: $0) }
        readPreferences()
    }
    /// One part of the routine, for every day or for one kind of day.
    func setRoutine(_ part: WritableKeyPath<AppPreferences.Daily, Bool>, _ on: Bool, days: [String] = ["weekday", "weekend"]) {
        var changes = [String: Any]()
        for day in days {
            var routine = day == "weekday" ? prefs.weekday : prefs.weekend
            routine[keyPath: part] = on
            changes[day] = ["morning": routine.morning, "evening": routine.evening]
        }
        prefer(days.count == 1 ? days[0].capitalized + " routine saved" : nil, changes)
    }

    // MARK: Starting

    /// An ordinary start shows the chosen tab. A link, a widget or a reminder then opens its own page over it.
    func openChosenTab() { tab = SectionTab.allCases.first { $0.rawValue.lowercased() == prefs.openingTab } ?? .today }

    func swipe(_ what: Swipe, _ item: Item) {
        switch what {
        case .complete: toggle([item.id], complete: !item.done)
        case .file: modal = .move([item.id])
        case .schedule: modal = .schedule([item.id])
        case .delete: send("deleteTasks", ["ids": [item.id]], toast: "Task deleted")
        case .none: break
        }
    }
}

/// The buttons behind a row of Inbox. The first one is also what a full swipe does.
struct SwipeButtons: View {
    @Environment(Planner.self) private var model
    let what: Swipe, item: Item
    /// Filing has always had Complete beside it.
    var completes = false
    var body: some View {
        if what != .none { button(what) }
        if completes && what == .file { button(.complete) }
    }
    private func button(_ what: Swipe) -> some View {
        Button { model.swipe(what, item) } label: { Label(what == .complete && item.done ? "Reopen" : what.name, systemImage: what.icon) }.tint(what.tint)
    }
}

/// The heading of a section of Today. It folds with a tap, and has an arrow once the person used that.
struct FoldHeading: View {
    @Environment(Planner.self) private var model
    let section: String, title: String
    var body: some View {
        let folded = model.folded(section)
        Button { model.fold(section, folded != true) } label: {
            HStack(spacing: 6) {
                Text(title).sectionLabel()
                if let folded { Image(systemName: folded ? "chevron.down" : "chevron.up").iconFont(12, weight: .semibold).foregroundStyle(Color.muted).accessibilityHidden(true) }
                Spacer(minLength: 0)
            }.contentShape(Rectangle().inset(by: -13))
        }.buttonStyle(.plain).accessibilityLabel(title)
            .accessibilityAddTraits(.isHeader).accessibilityValue(folded == true ? "Collapsed" : "Expanded")
    }
}
