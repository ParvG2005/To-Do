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
        return convert(value).formatted(.number.precision(.fractionLength(0...(displayUnit == "ml" ? 0 : (displayUnit == "oz" || displayUnit == "glasses" ? 1 : 2))))) + (displayUnit.isEmpty ? "" : " " + displayUnit)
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
    static func tint(_ key:String) -> Color {
        switch key {
        case "purple": .plum
        case "rose": Color(red:0.69,green:0.31,blue:0.48)
        case "teal": Color(red:0.09,green:0.47,blue:0.51)
        case "olive": Color(red:0.42,green:0.48,blue:0.17)
        default: .folder(key)
        }
    }
    var quick: Bool {
        let required = fields.filter { !$0.hidden && $0.required && $0.type != "derived" }
        return required.count == 1 && ["yesNo","count"].contains(required[0].type)
    }
    var targetField: TrackField? { fields.first { $0.id == goal?.fieldId } }
    func amount(_ n:Double) -> String { targetField?.formatted(n) ?? n.formatted(.number.precision(.fractionLength(0...2))) }
    func summary(_ values:[TrackValue]) -> String {
        fields.compactMap { f -> String? in
            guard let v = values.first(where:{ $0.fieldId == f.id }) else { return nil }
            if !v.choices.isEmpty { return f.options.filter { v.choices.contains($0.id) }.map(\.name).joined(separator:", ") }
            if f.type == "yesNo" { return f.role == "medicationTaken" ? (v.value == "true" ? "Taken" : "Skipped") : (v.value == "true" ? f.name : "No") }
            if f.type == "time" { return v.value.reminderTime }
            if let number = Double(v.value), f.type != "text" { return (f.displayUnit.isEmpty ? f.name + " " : "") + f.formatted(number) }
            return v.value
        }.joined(separator:" · ")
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
        else if quick && t.quick { send("logEntry",["trackerId":t.id,"quick":true],toast:"Entry logged") }
        else { modal = .trackLog(LogContext(tracker:t)) }
    }
}
