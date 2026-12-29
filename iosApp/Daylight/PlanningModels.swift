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
    /// The first date from `day` on with its weekday, or its day of the month. `day` itself when it names neither.
    func first(from day:String) -> String? {
        guard let start = day.planDate else { return nil }
        return (0..<366).lazy.map { start.daysLater($0) }.first {
            (weekdays.isEmpty || weekdays.contains(Calendar.current.component(.weekday,from:$0))) &&
                (monthDay == nil || monthDay == Calendar.current.component(.day,from:$0))
        }.map(Dates.day)
    }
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
/// The deadline of one task or one date of a repeating task, and what to say about it.
struct DeadlineState: Decodable, Equatable {
    var occurrenceId: String?
    var deadline: Due?
    let overdue, dueSoon, endsLate: Bool
}
/// One change to a deadline. On a repeating task `scope` is "future" or "all" when it changed more than one date.
struct DeadlineMove: Decodable, Equatable {
    let at: Int64
    var from, to: Due?
    var scope: String?
}
struct PlanEvent: Decodable, Identifiable {
    let taskId, kind: String
    var occurrenceId: String?
    var block: WorkBlock?
    var start: Due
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
    /// A deadline that is near, and work that ends after its deadline. Worked out in the shared core.
    var dueSoon, endsLate: Bool?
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
    /// False when this weekday has no capacity: `capacity` is then 0 and nothing can be over it.
    var capacitySet: Bool?
    var id: String { date }
    var hasCapacity: Bool { capacitySet ?? true }
    /// Repeats with neither work nor a deadline, which have no other place in a week.
    var repeats: Int { events.filter { $0.kind == "occurrence" }.count }
    /// A capacity of 0 marks a closed day (DESIGN capacity): work placed on it is noted, not flagged as overload.
    var isClosed: Bool { closed ?? (capacity == 0) }
    var overBy: Int { isClosed || !hasCapacity ? 0 : max(0,minutes-capacity) }
    /// The time planned on this day. It never says that time is free.
    var load: String { !isClosed ? minutes.durationLabel : minutes > 0 ? "Closed · " + minutes.durationLabel : "Day off" }
    /// "3h 30m planned of 2h"
    var loadText: String { MovePreview.Load.text(minutes,hasCapacity ? capacity : nil,closed:isClosed) }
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
    /// What a chip on the week plan starts with: "9 AM", or "All day".
    func chipStart(_ format:String) -> String { start.time == nil ? "All day" : startTime(format) }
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
/// What Today shows above the timeline: work on now, the closest thing after it, and work whose time has passed.
struct TodayFocus: Decodable {
    var current, next: PlanEvent?
    var missed = [PlanEvent]()
    /// What Today's Unscheduled tray lists: a task already shown under Missed work is left out. Plan lists them all.
    func tray(_ unscheduled:[String]) -> [String] {
        let shown = Set(missed.map(\.taskId))
        return unscheduled.filter { !shown.contains($0) }
    }
}
extension PlanEvent {
    /// Minutes from the clock on screen to a moment, so "10:05" and "25m left" always agree.
    private func minutes(from now:Date, to moment:Date) -> Int {
        max(0,Int((moment.timeIntervalSince1970/60).rounded(.down) - (now.timeIntervalSince1970/60).rounded(.down)))
    }
    /// "until 10:30 AM · 25m left"
    func remaining(_ now:Date, _ format:String) -> String {
        guard let end = blockEnd else { return timeRange(format) }
        return "until \(Dates.clock(end,format)) · \(minutes(from:now,to:end).durationLabel) left"
    }
    /// "3 PM · in 2h", "Due 6 PM", or the day as well when it is not today.
    func upcoming(_ now:Date, _ format:String, calendar:Calendar = .current) -> String {
        let at = start.localDate, clock = Dates.clock(at,format)
        let today = calendar.isDate(at,inSameDayAs:now)
        if kind == "deadline" { return today ? "Due " + clock : "Due tomorrow " + clock }
        return today ? "\(clock) · in \(minutes(from:now,to:at).durationLabel)" : "Tomorrow " + clock
    }
}
extension WorkBlock {
    /// When the work is over: its last minute, or the end of its last day.
    var end: Date {
        time == nil ? Calendar.current.startOfDay(for:start.localDate).daysLater(days) : start.localDate.addingTimeInterval(Double(durationMin)*60)
    }
}
extension Due {
    /// Where the clock starts when a time is added: 5 PM, or the next full hour once that has passed. Never the current time.
    static func firstTime(on day:Date, now:Date, calendar:Calendar = .current) -> Date {
        let evening = calendar.date(bySettingHour:17,minute:0,second:0,of:day) ?? day
        guard calendar.isDate(day,inSameDayAs:now), evening <= now else { return evening }
        let hour = calendar.component(.hour,from:now) + 1
        return calendar.date(bySettingHour:min(hour,23),minute:hour > 23 ? 59 : 0,second:0,of:day) ?? evening
    }
    /// The moment a deadline passes: its time, or the end of its day.
    var closes: Date { time == nil ? Calendar.current.startOfDay(for:localDate).daysLater(1) : localDate }
}
/// Asked before a project ends the repeating steps inside it.
struct FinishQuestion: Equatable {
    let ids, names: [String]
    var message: String {
        let list = names.quotedList
        return names.count == 1 ? "\(list) repeats. Finishing ends it. You can undo this." : "\(list) repeat. Finishing ends them. You can undo this."
    }
}
extension [TaskReminder] {
    /// Ties reminders to what a new task has: its work, else its deadline, else each time it repeats.
    func anchored(work:Bool, deadline:Bool, repeats:Bool) -> [TaskReminder] {
        let anchor = work ? "block" : deadline ? "deadline" : repeats ? "occurrence" : nil
        return compactMap { alert in
            if alert.anchor == "none" { return alert }
            guard let anchor else { return nil }
            var copy = alert
            copy.anchor = anchor
            copy.blockId = nil
            return copy
        }
    }
}
extension Planner {
    /// "Fri 1 Jan 5 PM", or "Fri 1 Jan · End of day".
    func label(_ due:Due) -> String { label(due,nil) }
    func label(_ due:Due, _ days:TemplateDays?) -> String { name(due,days) + (due.time == nil ? " · End of day" : "") }
    /// The day and time: "Fri 1 Jan 5 PM", or "Day 4, 5 PM" in a template.
    func name(_ due:Due, _ days:TemplateDays?) -> String { days?.name(due,state.settings.timeFormat) ?? due.label(now,state.settings.timeFormat) }
    /// "Every week · Fri · 5 PM".
    func label(_ rule:RepeatRule) -> String {
        ([rule.description] + (rule.times.isEmpty ? [] : [rule.times.map { $0.reminderTime(state.settings.timeFormat) }.joined(separator:", ")])).joined(separator:" · ")
    }
    /// The same inside a sentence: "tomorrow 5 PM".
    func inline(_ due:Due, _ days:TemplateDays? = nil) -> String {
        let label = name(due,days)
        return label.hasPrefix("To") || days != nil ? label.prefix(1).lowercased() + label.dropFirst() : label
    }
    /// The history is read again on other days, so it names dates and never says today or tomorrow.
    func label(_ move:DeadlineMove) -> String {
        func fixed(_ due:Due) -> String { due.localDate.label("EEE d MMM") + (due.time == nil ? "" : " " + Dates.clock(due.localDate,state.settings.timeFormat)) }
        let dates = move.scope == "future" ? " for this and future dates" : move.scope == "all" ? " for all dates" : ""
        let from = move.from.map(fixed) ?? ""
        guard let to = move.to.map(fixed) else { return "Deadline removed\(dates), was \(from)" }
        return move.from == nil ? "Deadline set to \(to)\(dates)" : "Deadline changed from \(from) to \(to)\(dates)"
    }
    /// What happened to a task, newest first. The changes to the next date of a repeating one are its own.
    func history(_ item:Item) -> [(at:Int64,text:String)] {
        let next = item.repeatRule == nil ? nil : item.nextOccurrenceId.flatMap { store.occurrence(id:item.id,occurrenceId:$0) }
        let own = (next?.deadlineHistory ?? []).map { DeadlineMove(at:$0.at,from:$0.from.map(Due.init),to:$0.to.map(Due.init),scope:$0.scope) }
        let done = item.history.map { (at:$0.at,text:$0.overrideBlocked == true ? "Completed while blocked" : $0.done ? "Completed" : "Reopened") }
        return (done + (item.deadlineHistory + own).map { (at:$0.at,text:label($0)) }).sorted { $0.at > $1.at }
    }
    /// "Tomorrow 7 AM · 1h", or "Tomorrow · All day".
    func label(_ block:WorkBlock, _ days:TemplateDays? = nil) -> String {
        name(block.start,days) + " · " + (block.time != nil ? block.durationMin.durationLabel : block.days > 1 ? "\(block.days) days" : "All day")
    }
}
extension Item {
    /// How long its planned work takes, for one that was given no length.
    var plannedMin: Int? {
        let minutes = blocks.reduce(0) { $0 + ($1.time == nil ? 0 : $1.durationMin) }
        return minutes > 0 ? minutes : nil
    }
    /// The work an edit form changes: the next block that isn't over, else the last one.
    func work(at now:Date) -> WorkBlock? { blocks.first { $0.end > now } ?? blocks.last }
}
extension [String] {
    /// “A”, “B”, “C” and 2 more
    var quotedList: String {
        var names = prefix(3).map { "“\($0)”" }
        if count > 3 { names.append("\(count - 3) more") }
        return names.count < 2 ? names.joined() : names.dropLast().joined(separator:", ") + " and " + names[names.count-1]
    }
}
extension Int {
    /// The one style for a length of time: "25m", "2h", "1h 30m". VoiceOver gets `inWords`.
    var durationLabel: String {
        if self < 60 { return "\(self)m" }
        return "\(self/60)h" + (self%60 == 0 ? "" : " \(self%60)m")
    }
}
/// Text with a length of time in it: shown short ("1h 10m"), read aloud in full words.
struct LengthText: View {
    let text: String
    init(_ text: String) { self.text = text }
    var body: some View { Text(text).accessibilityLabel(text.inWords) }
}
extension String {
    /// Each length of time in full words: "1h 10m left" becomes "1 hour 10 minutes left".
    var inWords: String {
        replacing(/\b(?:(\d+)h(?: (\d+)m)?|(\d+)m)\b/) { found in
            [(found.1,"hour"),(found.2 ?? found.3,"minute")].compactMap { n, unit in
                n.map { "\($0) \(unit)" + ($0 == "1" ? "" : "s") }
            }.joined(separator:" ")
        }
    }
    /// A stored "2026-12-25" as "25 Dec 2026".
    var dayLabel: String { planDate?.label("d MMM yyyy") ?? self }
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
        // Week 1 has at least four days in the new year, as on Android.
        cal.minimumDaysInFirstWeek = 4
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
    /// Deletes an occurrence and the ones after it (as on Android): the series ends the day before,
    /// or the task goes when nothing would be left.
    func endSeries(_ id:String, from occurrence:String) {
        guard var rule = state.item(id)?.repeatRule,
              let day = occurrence.split(separator:"@").last.flatMap({ String($0.prefix(10)).planDate }) else { return }
        let last = Dates.day(day.daysLater(-1))
        if last < rule.startDate { send("deleteTasks",["ids":[id]],toast:"Task deleted"); return }
        rule.count = nil
        rule.until = last
        send("setRepeat",["id":id,"repeatRule":rule.payload,"occurrenceId":occurrence,"scope":"future"],toast:"Future occurrences removed")
    }
}
struct BlockedAction: Identifiable {
    let id = UUID()
    let ids: [String]
    let occurrence: String?
    var waitingOn = [String]()
    /// The question came from finishing a project, so the answer has to finish it as well.
    var finishing = false
    /// The first task in the way that can be opened. A locked Private one can't.
    func blocker(_ state:LibraryState) -> Item? {
        let branch = Set(state.branch(ids).map(\.id))
        let open = state.branch(ids).flatMap(\.blockedBy).filter { !branch.contains($0) }.compactMap { state.item($0) }.filter { !$0.done }
        return waitingOn.lazy.compactMap { name in open.first { $0.title == name } }.first ?? open.first
    }
    func reason(_ state:LibraryState) -> String {
        guard !waitingOn.isEmpty else {
            let task = ids.compactMap { state.item($0) }.first(where:{!$0.blockedBy.isEmpty})
            let blocker = task?.blockedBy.first(where:{!ids.contains($0)}).flatMap { state.item($0)?.title } ?? "A prerequisite"
            return "“\(blocker)” is still open. \(task?.title ?? "This task") depends on it."
        }
        let list = waitingOn.quotedList
        let subject = ids.count == 1 ? (state.item(ids[0])?.title ?? "This task") + " depends" : "These tasks depend"
        return waitingOn.count == 1 ? "\(list) is still open. \(subject) on it." : "\(list) are still open. \(subject) on them."
    }
}
extension LibraryState {
    /// These tasks and every step inside them.
    func branch(_ ids:[String]) -> [Item] {
        var seen = Set<String>(), next = ids, found = [Item]()
        while let id = next.popLast() {
            guard seen.insert(id).inserted, let task = item(id) else { continue }
            found.append(task)
            next += children(id).map(\.id)
        }
        return found
    }
    /// Unfinished repeating steps below these tasks, in list order. A ticked task that repeats itself only completes its date.
    func repeatingSteps(in ids:[String]) -> [Item] {
        let below = Set(branch(ids.flatMap { children($0).map(\.id) }).map(\.id))
        return tasks.filter { below.contains($0.id) && $0.repeatRule != nil && !$0.done }
    }
    /// The rows an outline draws: every step except those inside a closed task.
    func rows(_ items:[Item], closed:Set<String>) -> [Item] {
        items.flatMap { [$0] + (closed.contains($0.id) ? [] : rows(children($0.id).openFirst,closed:closed)) }
    }
    /// The nearest parent that repeats. It owns the dates of its steps, so they can't have their own.
    func repeatingParent(_ id:String) -> Item? {
        var next = item(id)?.parentId
        while let parent = next.flatMap({ item($0) }) {
            if parent.repeatRule != nil { return parent }
            next = parent.parentId
        }
        return nil
    }
    /// Tasks that can be linked to `id`: not itself, its parents or steps, and not linked already (as on Android).
    func linkable(to id:String, matching query:String) -> [Item] {
        let parents = Dictionary(tasks.map { ($0.id,$0.parentId) },uniquingKeysWith:{ a,_ in a })
        func above(_ id:String) -> Set<String> {
            var found = Set<String>(), next = parents[id] ?? nil
            while let parent = next, found.insert(parent).inserted { next = parents[parent] ?? nil }
            return found
        }
        let linked = Set(dependencies.compactMap { $0.to == id ? $0.from : $0.from == id ? $0.to : nil })
        let ancestors = above(id)
        return visible.filter { task in
            task.id != id && !linked.contains(task.id) && !ancestors.contains(task.id) && !above(task.id).contains(id) &&
                (query.clean.isEmpty || task.title.localizedStandardContains(query.clean))
        }
    }
    /// Open tasks a new one can wait on or block: not linked in the sheet yet, and not a task it will be a step of.
    func linkable(to form:NewTask, parent:String?, matching query:String) -> [Item] {
        var ancestors = Set<String>(), next = parent
        while let id = next, ancestors.insert(id).inserted { next = item(id)?.parentId }
        let taken = ancestors.union(form.waitsOn).union(form.holdsUp)
        return visible.filter { !$0.done && !taken.contains($0.id) && (query.clean.isEmpty || $0.title.localizedStandardContains(query.clean)) }
    }
    /// Typed prerequisite titles the store would skip: no open task outside Private and archived lists has that name.
    func unmatchedPrerequisites(_ titles:[String], parent:String?) -> [String] {
        var ancestors = Set<String>(), next = parent
        while let id = next, ancestors.insert(id).inserted { next = item(id)?.parentId }
        let open = Set(visible.filter { !$0.done && !ancestors.contains($0.id) && isPublicList($0.listId) }.map { $0.title.lowercased() })
        return titles.filter { !open.contains($0.lowercased()) }
    }
    func isPublicList(_ id:String?) -> Bool { id == nil || folder(id)?.isPrivate == false }
    /// False as well when a task can't be found, so callers never take an unknown task for a public one.
    func isPublic(_ ids:[String]) -> Bool { ids.allSatisfy { id in item(id).map { isPublicList($0.listId) } ?? false } }
}
