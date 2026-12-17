import SwiftUI

struct TrackOption: Codable, Identifiable {
    var id = UUID().uuidString
    var name: String
}
struct TrackField: Codable, Identifiable {
    var id = UUID().uuidString
    var name: String, type: String
    var required = true, unit = "", displayUnit = ""
    var options = [TrackOption]()
    var hidden = false
    var role, formula: String?
    var inputs = [String]()
    var defaultValue: String?
    static let types = ["number","duration","time","yesNo","scale","single","multi","text","count","derived"]
    static let labels = ["Number + unit","Duration","Time of day","Yes / No","1–5 scale","Choice","Multiple choice","Text","Count","Derived"]
    var label: String { Self.labels[Self.types.firstIndex(of:type) ?? 0] }
    var units: [String] {
        [["kg","lb"],["in","cm"],["glasses","ml","oz"]].first { $0.contains(unit) } ?? [unit]
    }
    func convert(_ value:Double, storing:Bool = false) -> Double {
        let scales = ["kg":1.0,"lb":0.45359237,"cm":1,"in":2.54,"glasses":250,"ml":1,"oz":29.5735]
        let multiplier = (scales[unit] ?? 1)/(scales[displayUnit] ?? 1)
        return storing ? value/multiplier : value*multiplier
    }
    func formatted(_ value:Double) -> String {
        if type == "duration" || formula == "elapsed" { return Int(value.rounded()).durationLabel }
        let shown = convert(value)
        let unit = displayUnit == "glasses" && shown == 1 ? "glass" : displayUnit
        return shown.formatted(.number.precision(.fractionLength(0...(displayUnit == "ml" ? 0 : (displayUnit == "oz" || displayUnit == "glasses" ? 1 : 2))))) + (unit.isEmpty ? "" : " " + unit)
    }
}
struct TrackGoal: Codable {
    var period = "day", target = 1.0
    var fieldId: String?
    var atMost = false
    var start, end, rangeId: String?
}
struct TrackValue: Codable {
    var fieldId: String, value = "", choices = [String]()
}
struct TrackLink: Codable {
    var taskId, trackerId: String
    var values: [TrackValue]
}
struct TrackEntry: Decodable, Identifiable {
    struct Version: Decodable { let editedAt: Int64; let values: [TrackValue] }
    let id, trackerId: String
    let at: Int64
    let zone, day, source: String
    let sourceId: String?
    let deletedAt: Int64?
    let values: [TrackValue]
    let history: [Version]
    var date: Date { Date(timeIntervalSince1970:Double(at)/1000) }
    func value(_ key:String) -> String? { values.first { $0.fieldId == key }?.value }
}
struct Tracker: Codable, Identifiable {
    var id, name: String
    var fields: [TrackField]
    var starterKind: String?
    var icon, color: String
    var isPrivate: Bool
    var checkIn: String
    var goal: TrackGoal?
    var repeatRule: RepeatRule?
    var alerts: [TaskReminder]
    var healthRead, healthWrite, archived: Bool
    var order: Int
    var deletedAt: Int64?
    var active: Bool { !archived && deletedAt == nil }
    var locked: Bool { isPrivate && fields.isEmpty }
    var tint: Color { Self.tint(color) }
    static let colors = ["blue","moss","purple","rose","teal","slate","olive"]
    /// DESIGN Tracker palette with Dark variants (shared values with the widget palette).
    static func tint(_ key:String) -> Color { .tracker(key) }
    var quick: Bool {
        let required = fields.filter { !$0.hidden && $0.required && $0.type != "derived" }
        return required.count == 1 && ["yesNo","count"].contains(required[0].type)
    }
    var targetField: TrackField? { fields.first { $0.id == goal?.fieldId } }
    /// One-tap "+1" only makes sense for small counts (glasses of water, yes/no).
    /// Large daily goals such as 8,000 steps open the log sheet instead.
    static func quickIncrement(quick:Bool, goalTarget:Double?) -> Bool {
        quick && (goalTarget ?? 0) < 100
    }
    var quickIncrement: Bool { Self.quickIncrement(quick:quick,goalTarget:goal?.target) }
    /// Compact text for the small progress ring: durations as "5h48", large numbers as "8.2K".
    static func ringLabel(_ total:Double, field:TrackField?) -> String {
        if let field, field.type == "duration" || field.formula == "elapsed" {
            let minutes = max(0,Int(total.rounded()))
            if minutes < 60 { return "\(minutes)m" }
            let rest = minutes % 60
            return "\(minutes/60)h" + (rest == 0 ? "" : String(format:"%02d",rest))
        }
        let shown = field?.convert(total) ?? total
        if abs(shown) >= 1000 { return shown.formatted(.number.notation(.compactName).precision(.fractionLength(0...1))) }
        return shown.formatted(.number.precision(.fractionLength(0...1)))
    }
    func amount(_ n:Double) -> String { targetField?.formatted(n) ?? n.formatted(.number.precision(.fractionLength(0...2))) }
    func summary(_ values:[TrackValue], _ timeFormat:String) -> String {
        fields.compactMap { f -> String? in
            guard let v = values.first(where:{ $0.fieldId == f.id }) else { return nil }
            if !v.choices.isEmpty { return f.options.filter { v.choices.contains($0.id) }.map(\.name).joined(separator:", ") }
            if f.type == "yesNo" { return f.role == "medicationTaken" ? (v.value == "true" ? "Taken" : "Skipped") : (v.value == "true" ? f.name : "No") }
            if f.type == "time" { return v.value.reminderTime(timeFormat) }
            if let number = Double(v.value), f.type != "text" { return (f.displayUnit.isEmpty ? f.name + " " : "") + f.formatted(number) }
            return v.value
        }.joined(separator:" · ")
    }
}
/// A day in the "This week" strip: nothing logged, logged without meeting the goal, or goal met.
enum TrackDayMark: Equatable {
    case empty, excused, logged, met
    var spoken: String {
        switch self {
        case .empty: return "nothing logged"
        case .excused: return "excused"
        case .logged: return "logged, goal not met"
        case .met: return "goal met"
        }
    }
    /// Mirrors the shared GoalHistory rules: a day sums the goal field (or counts entries);
    /// an "at most" goal is only met once the day has ended.
    static func day(total:Double, logged:Bool, goal:TrackGoal?, ended:Bool) -> TrackDayMark {
        guard logged else { return .empty }
        guard let goal else { return .logged }
        let met = goal.atMost ? ended && total <= goal.target : total >= goal.target
        return met ? .met : .logged
    }
}
struct TrackProgress: Decodable, Identifiable {
    struct Cycle: Decodable { let average:Int; let next, earliest, latest, ovulation, fertileStart, fertileEnd:String }
    struct Dose: Decodable, Identifiable {
        let occurrenceId, alertId, time:String
        let taken:Bool?
        var id:String { occurrenceId }
    }
    let trackerId:String
    var id:String { trackerId }
    let due:Bool
    let todayCount:Int
    let total:Double
    let met:Bool
    let streak,best,missed,completed:Int
    let start,end:String?
    let cycle:Cycle?
    let doses:[Dose]
    let scheduled,taken:Int
    /// Seven days from the configured first weekday. `met` is nil when the goal isn't daily;
    /// locked Private trackers get an empty list. Optional so older payloads still decode.
    struct WeekDay: Decodable { let day:String; let logged:Bool; let met:Bool?; let excused:Bool? }
    let week:[WeekDay]?
}
struct TrackExcuse: Decodable, Identifiable {
    let id,start,end,note:String
    let trackerId:String?
}
struct TrackData: Decodable {
    var trackers = [Tracker](), entries = [TrackEntry](), progress = [TrackProgress]()
    var links = [TrackLink](), excuses = [TrackExcuse](), starters = [Tracker]()
    var active:[Tracker] { trackers.filter(\.active) }
    func item(_ id:String) -> Tracker? { trackers.first { $0.id == id } }
    func stats(_ id:String) -> TrackProgress? { progress.first { $0.trackerId == id } }
    func logs(_ id:String) -> [TrackEntry] { entries.filter { $0.trackerId == id && $0.deletedAt == nil }.sorted { $0.at > $1.at } }
    /// Locked trackers are redacted to the same name; number them in display order so they can be told apart.
    func displayName(_ t:Tracker) -> String {
        guard t.locked else { return t.name }
        let locked = active.filter(\.locked)
        guard locked.count > 1, let index = locked.firstIndex(where:{ $0.id == t.id }) else { return t.name }
        return t.name + " " + String(index + 1)
    }
    /// Day marks for `days` (yyyy-MM-dd). Daily goals are judged per day; longer periods use the
    /// current period's result, so a logged day only fills once the period's goal is met.
    func weekMarks(_ t:Tracker, days:[String], today:String) -> [TrackDayMark] {
        let shared = Dictionary((stats(t.id)?.week ?? []).map { ($0.day,$0) },uniquingKeysWith:{ a,_ in a })
        let grouped = Dictionary(grouping:logs(t.id),by:\.day)
        let periodMet = stats(t.id)?.met == true
        let breaks = excuses.filter { $0.trackerId == nil || $0.trackerId == t.id }
        return days.map { day in
            // Prefer the shared core's per-day result; compute locally only for older payloads.
            if let item = shared[day] {
                if item.met == true { return .met }
                if item.logged { return .logged }
                return item.excused == true ? .excused : .empty
            }
            let items = grouped[day] ?? []
            if items.isEmpty && breaks.contains(where:{ $0.start <= day && $0.end >= day }) { return .excused }
            guard let goal = t.goal, goal.period == "day" else {
                return items.isEmpty ? .empty : (periodMet ? .met : .logged)
            }
            let total = goal.fieldId.map { id in items.reduce(0) { $0 + (Double($1.value(id) ?? "") ?? 0) } } ?? Double(items.count)
            return TrackDayMark.day(total:total,logged:!items.isEmpty,goal:goal,ended:day < today)
        }
    }
}
struct LogContext {
    var tracker:Tracker
    var entry:TrackEntry?
    var occurrenceId, alertId, taskId:String?
    var prefills:[TrackValue] = []
    var initialDate:Date?
}
extension Planner {
    func adherence(trackerID:String,start:Date,end:Date) -> (taken:Int, scheduled:Int) {
        let raw = store.adherence(trackerId:trackerID,start:Dates.day(start),end:Dates.day(end))
        guard let pair = try? JSONDecoder().decode([Int].self,from:Data(raw.utf8)), pair.count == 2 else { return (0,0) }
        return (pair[0],pair[1])
    }

    func openReminderLog(ownerId:String, occurrenceId:String, alertId:String, quick:Bool) {
        Task {
            if state.tracking.item(ownerId)?.locked == true, !(await unlock()) { return }
            guard let t = state.tracking.item(ownerId), t.active, !t.locked else { return }
            if quick && t.quick && !t.isPrivate {
                send("logEntry",["trackerId":ownerId,"occurrenceId":occurrenceId,"alertId":alertId,"quick":true],toast:"Entry logged")
            } else {
                modal = .trackLog(LogContext(tracker:t,occurrenceId:occurrenceId,alertId:alertId))
            }
        }
    }
    func trackLog(_ t:Tracker, quick:Bool = false) {
        if t.locked { Task { if await unlock(), let item = state.tracking.item(t.id) { trackLog(item) } } }
        else if quick && t.quickIncrement { send("logEntry",["trackerId":t.id,"quick":true],toast:"Entry logged") }
        else { modal = .trackLog(LogContext(tracker:t)) }
    }
}
