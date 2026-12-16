import SwiftUI

extension Encodable {
    var payload: [String:Any] {
        guard let data = try? JSONEncoder().encode(self),
              let fields = try? JSONSerialization.jsonObject(with:data) as? [String:Any] else { return [:] }
        return fields
    }
}
struct WorkBlock: Codable, Identifiable, Equatable {
    var id = ""
    var date: String
    var time, zone: String?
    var durationMin = 30, days = 1
    var epochMillis: Int64?
    var start: Due { Due(date:date,time:time,zone:zone,epochMillis:epochMillis) }
    static func new(_ date:Date) -> Self {
        Self(date:Dates.day(date),time:Dates.format("HH:mm").string(from:date),zone:TimeZone.current.identifier)
    }
}
struct RepeatRule: Codable, Equatable {
    struct Pause: Codable, Equatable { var start: String; var end: String? }
    var frequency = "daily"
    var startDate: String
    var interval = 1
    var weekdays = [Int]()
    var monthDay, nth: Int?
    var times = [String]()
    var until: String?
    var count: Int?
    var zone: String?
    var skipWeekends = false
    var pauses = [Pause]()
    /// True while a pause covers `day` (yyyy-MM-dd); Task detail then shows "Paused", as on Android.
    func paused(on day:String) -> Bool { pauses.contains { $0.start <= day && ($0.end ?? "9999-12-31") >= day } }
    var description: String {
        let unit = ["daily":"day","weekly":"week","monthly":"month","yearly":"year"][frequency] ?? "day"
        var text = interval == 1 ? "Every \(unit)" : "Every \(interval) \(unit)s"
        if !weekdays.isEmpty { text += " · " + weekdays.filter { (1...7).contains($0) }.map { Calendar.current.shortWeekdaySymbols[$0-1] }.joined(separator:", ") }
        if let monthDay { text += " · day \(monthDay)" }
        return text
    }
}
struct TaskEdge: Decodable { let from, to: String }
struct SavedPeriod: Decodable, Identifiable {
    let id, name: String
    var start, end, listId, tag: String?
    var rollingDays: Int?
    func dates(_ now:Date) -> (Date,Date) {
        if let rollingDays { return (now, now.daysLater(rollingDays-1)) }
        return (start?.planDate ?? now, end?.planDate ?? now.daysLater(6))
    }
}
struct PlanEvent: Decodable, Identifiable {
    let taskId, kind: String
    var occurrenceId: String?
    var block: WorkBlock?
    let start: Due
    let minutes, missed: Int
    let overlap, done: Bool
    let blockedBy: [String]
    let status: String
    /// Locked Private work: taskId is "private"; draw untitled, never open detail (Kotlin always encodes this key).
    var locked = false
    /// Timed blocks only: this day's part of the block, epoch ms [start, end). `start`/`block` keep the whole block,
    /// so a block crossing midnight appears on both days with its full time range.
    var segmentStart: Int64?
    var segmentEnd: Int64?
    var id: String { [taskId,occurrenceId ?? "",kind,block?.id ?? "",start.date,start.time ?? "",locked ? "\(minutes)/\(block?.durationMin ?? 0)" : ""].joined(separator:"/") }
}
struct PlanDay: Decodable, Identifiable {
    let date: String
    let minutes, capacity, recurringMinutes, commitments, deadlines, completed, privateCount: Int
    let events: [PlanEvent]
    /// Shared definition of "due": every deadline (timed or not) plus date-only occurrences. Optional for older cores.
    var due: Int?
    /// Shared flag: capacity for this weekday is exactly 0.
    var closed: Bool?
    var id: String { date }
    /// A capacity of 0 marks a closed day (DESIGN capacity): work placed on it is noted, not flagged as overload.
    var isClosed: Bool { closed ?? (capacity == 0) }
    var over: Bool { !isClosed && minutes > capacity }
    var load: String {
        if isClosed { return minutes > 0 ? "Closed · " + minutes.durationLabel : "Closed" }
        return over ? "Over by " + (minutes-capacity).durationLabel : minutes.durationLabel
    }
}
struct PlanReport: Decodable {
    var days = [PlanDay]()
    var minutes = 0, capacity = 0, recurringMinutes = 0, commitments = 0, deadlines = 0, completed = 0, taskCount = 0
    var unscheduled = [String]()
    var overdue = [PlanEvent]()
    var due: Int?
}
extension PlanEvent {
    /// End of the whole timed block (start + duration), when this event is a timed work block.
    var blockEnd: Date? {
        guard kind == "block", let block, block.time != nil else { return nil }
        return start.localDate.addingTimeInterval(Double(block.durationMin)*60)
    }
    /// This day's part starts on a later day than the block itself (it continues past midnight).
    func continues(calendar:Calendar = .current) -> Bool {
        guard let segmentStart else { return false }
        let segment = Date(timeIntervalSince1970:Double(segmentStart)/1000)
        return !calendar.isDate(segment,inSameDayAs:start.localDate)
    }
    /// The block's own time range, never the day's slice: "22:30–01:30", with "↳ Tue" in front on the
    /// day it continues into. Deadlines show their due time.
    func timeRange(_ format:String, calendar:Calendar = .current) -> String {
        let from = start.localDate
        guard kind != "deadline" else { return Dates.clock(from,format) }
        if let end = blockEnd {
            let range = Dates.clock(from,format) + "–" + Dates.clock(end,format)
            return continues(calendar:calendar) ? "↳ " + from.label("EEE") + " " + range : range
        }
        guard minutes > 0 else { return Dates.clock(from,format) }
        return Dates.clock(from,format) + "–" + Dates.clock(from.addingTimeInterval(Double(minutes)*60),format)
    }
}
extension Int {
    var durationLabel: String {
        if self < 60 { return "\(self)m" }
        return "\(self/60)h" + (self%60 == 0 ? "" : " \(self%60)m")
    }
}
extension String {
    var planDate: Date? { Dates.format("yyyy-MM-dd").date(from:self) }
}
extension Date {
    func daysLater(_ days:Int) -> Date { Calendar.current.date(byAdding:.day,value:days,to:self) ?? self }
    func label(_ style:String) -> String { Dates.format(style).string(from:self) }
}
extension Planner {
    var calendar: Calendar {
        var cal = Calendar.current
        if state.settings.firstWeekday != 0 { cal.firstWeekday = state.settings.firstWeekday }
        return cal
    }
    func report(_ start:Date, _ end:Date, list:String? = nil, tag:String? = nil) -> PlanReport {
        let data = store.plan(start:Dates.day(start),end:Dates.day(end),listId:list,tag:tag)
        do { return try JSONDecoder().decode(PlanReport.self,from:Data(data.utf8)) }
        catch {
            Task { @MainActor [weak self] in self?.error = "Unable to read the selected dates. Please choose a different range." }
            return PlanReport()
        }
    }
    func changeOccurrence(_ event:PlanEvent, status:String, start:Due? = nil) {
        guard let key = event.occurrenceId else { return }
        var args: [String:Any] = ["id":event.taskId,"occurrenceId":key,"status":status]
        args["start"] = start?.fields
        send("editOccurrence",args,toast:"Occurrence updated")
    }
}
struct BlockedAction: Identifiable {
    let id = UUID()
    let ids: [String]
    let occurrence: String?
}
