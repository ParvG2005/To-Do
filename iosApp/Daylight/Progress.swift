import SwiftUI

// My progress. Every number is the size of a list, and opens it. The page never adds or compares by itself: all of it
// comes from the shared calculation, which other screens use too.

// MARK: Which days

extension Planner {
    private var today: String { Dates.day(now) }

    /// The first and last day of this request.
    func days(_ ask: ProgressRequest) -> (String, String) {
        let date = ask.date?.planDate ?? now
        switch ask.period {
        case "week":
            let first = date.daysLater(-((calendar.component(.weekday, from: date) - calendar.firstWeekday + 7) % 7))
            return (Dates.day(first), Dates.day(first.daysLater(6)))
        case "month":
            let first = date.daysLater(1 - calendar.component(.day, from: date))
            return (Dates.day(first), Dates.day(first.daysLater((calendar.range(of: .day, in: .month, for: first)?.count ?? 30) - 1)))
        case "custom": return (ask.start ?? today, ask.end ?? today)
        default: return (Dates.day(date), Dates.day(date))
        }
    }
    func title(_ ask: ProgressRequest) -> String {
        let (start, end) = days(ask)
        switch ask.period {
        case "day":
            if start == today { return "Today, \(start.shortDay)" }
            return start.dayName + (start.prefix(4) == today.prefix(4) ? "" : " \(start.prefix(4))")
        case "month": return start.planDate?.label("MMMM yyyy") ?? start
        default: return start.prefix(4) == today.prefix(4) || end.prefix(4) == today.prefix(4) ? span(start, end) : "\(start.dayLabel) – \(end.dayLabel)"
        }
    }
    /// Only a date away from today is kept, so that "this week" is still this week tomorrow.
    private func at(_ date: String, _ ask: ProgressRequest) -> ProgressRequest {
        var next = ask
        next.date = date
        let (start, end) = days(next)
        if start <= today && today <= end { next.date = nil }
        return next
    }
    func stepped(_ ask: ProgressRequest, _ by: Int) -> ProgressRequest {
        guard let start = days(ask).0.planDate else { return ask }
        let to = ask.period == "month" ? calendar.date(byAdding: .month, value: by, to: start) ?? start : start.daysLater(by * (ask.period == "day" ? 1 : 7))
        return at(Dates.day(to), ask)
    }
    func jumped(_ ask: ProgressRequest, to date: Date) -> ProgressRequest { at(Dates.day(date), ask) }
    func switched(_ ask: ProgressRequest, to period: String) -> ProgressRequest {
        guard period != ask.period else { return ask }
        let (start, end) = days(ask)
        var next = ProgressRequest(period: period, listId: ask.listId, tag: ask.tag, priority: ask.priority)
        if period == "custom" { next.start = start; next.end = end; return next }
        // The day that is in sight is kept: today when it is one of them.
        return at(start <= today && today <= end ? today : start, next)
    }
    /// What these days are held against, or nil for days to come: they have nothing to hold yet.
    func against(_ ask: ProgressRequest) -> String? {
        let (start, end) = days(ask)
        guard start <= today, let first = start.planDate, let last = end.planDate else { return nil }
        if ask.against == "custom", let from = ask.againstStart, let to = ask.againstEnd { return span(from, to) }
        if ask.against == "lastWeek" { return "the same weekday a week earlier" }
        return previous(ask, first, last)
    }
    fileprivate func previous(_ ask: ProgressRequest, _ first: Date, _ last: Date) -> String {
        let before = Dates.day(first.daysLater(-1))
        switch ask.period {
        case "day": return called("day", before, before)
        case "week": return called("week", Dates.day(first.daysLater(-7)), before)
        case "month": return called("month", Dates.day(calendar.date(byAdding: .month, value: -1, to: first) ?? first), before)
        default:
            let length = (calendar.dateComponents([.day], from: first, to: last).day ?? 0) + 1
            return length == 1 ? "the day before" : "the \(length) days before"
        }
    }
    /// The same days without what was only to be seen while Private was open. A tag may come from Private work.
    func publicOnly(_ ask: ProgressRequest) -> ProgressRequest {
        var next = ask
        next.tag = nil
        if !state.isPublicList(ask.listId) { next.listId = nil }
        return next
    }
    /// The dates and filters of Plan.
    func progressRequest(_ period: PlanPeriod, _ date: Date, _ range: SavedPeriod?) -> ProgressRequest {
        guard period == .custom, let range else { return at(Dates.day(date), ProgressRequest(period: period == .custom ? "week" : period.rawValue.lowercased())) }
        let (start, end) = range.dates(now)
        return ProgressRequest(period: "custom", start: Dates.day(start), end: Dates.day(end), listId: range.listId, tag: range.tag)
    }
}
extension String {
    /// "Thu 17 Dec"
    var dayName: String { planDate?.label("EEE d MMM") ?? self }
    var capitalizedFirst: String { prefix(1).uppercased() + dropFirst() }
}
func priorityName(_ key: String?) -> String { key == nil || key == "none" || key == "" ? "No priority" : "\(key!.capitalizedFirst) priority" }

// MARK: Words

/// A number of the page. `what` names the list behind it.
struct ProgressRow: Identifiable {
    let what, label: String
    let count: Int
    var note: String?
    var alert = false
    var id: String { what }
}

extension Planner {
    /// "2 more than this time last week". Nil while there is too little to compare, or nothing on the other side.
    func changeText(_ r: ProgressReport, _ what: String) -> String? {
        guard r.enoughData, r.current.length > 0, let c = r.changes.first(where: { $0.what == what }) else { return nil }
        let before = called(r.period, r.earlier.start, r.earlier.end)
        if c.nothing {
            // Either side can be the empty one. The page already says so about its own days.
            if what == "done", r.earlier.percent == nil { return "Nothing was planned \(before)" }
            if what == "onTime", r.earlier.onTimePercent == nil { return "No deadlines \(before)" }
            return nil
        }
        let point = sofar(r.period, r.earlier.start, r.earlier.end, partial: r.earlier.partial)
        if c.difference == 0 { return "Same as \(point)" }
        let n = abs(c.difference), more = c.difference > 0
        if what == "done" || what == "onTime" { return "\(more ? "Up" : "Down") \(counted(n, "point")) on \(point)" }
        let text = what == "minutes" ? "\(n.durationLabel) \(more ? "more" : "less") than \(point)" : "\(n) \(more ? "more" : "fewer") than \(point)"
        // Two periods of another length are only fair by the day.
        func rate(_ value: Double) -> String { what == "minutes" ? value.minutesLabel : value.plain }
        return r.sameLength ? text : "\(text). \(rate(c.nowPerDay)) a day, \(rate(c.beforePerDay)) before"
    }
    func doneText(_ p: PeriodProgress) -> String {
        if let percent = p.percent, !p.planned.isEmpty { return "\(percent)% of what was planned" + (p.partial ? " so far" : "") }
        if !p.ahead.isEmpty { return "Nothing planned has come up yet" }
        return p.added.isEmpty ? "Nothing was planned" : "Nothing was planned beforehand"
    }
    /// What the My progress row of Profile says about today.
    func progressNote(_ p: PeriodProgress) -> String {
        if !p.planned.isEmpty { return "\(p.done.count) of \(p.planned.count) done today" }
        return p.added.isEmpty ? "Nothing planned today" : "\(p.added.count) added today"
    }
    func dataNotes(_ r: ProgressReport) -> [String] {
        [r.current.approximate || r.earlier.approximate ? "Some of these days are based on current dates, from before changes were recorded." : nil,
         r.enoughData ? nil : "Not enough data yet. Comparisons start with 5 finished items and 7 days."].compactMap(\.self)
    }

    /// What still needs something.
    func openRows(_ r: ProgressReport) -> [ProgressRow] {
        let p = r.current
        var rows = [ProgressRow]()
        if !p.ahead.isEmpty { rows.append(ProgressRow(what: "ahead", label: "Planned ahead", count: p.ahead.count)) }
        rows.append(ProgressRow(what: "remaining", label: "Remaining", count: p.remaining.count))
        if let now = r.now {
            rows.append(ProgressRow(what: "overdue", label: "Overdue", count: now.overdue.count, alert: true))
            rows.append(ProgressRow(what: "coming", label: "Coming deadlines", count: now.coming.count, note: "Next 7 days"))
            if !now.carriedOver.isEmpty { rows.append(ProgressRow(what: "yesterday", label: "Left from yesterday", count: now.carriedOver.count)) }
        }
        rows.append(ProgressRow(what: "conflicts", label: "Conflicts", count: p.conflicts.count, note: p.conflicts.isEmpty ? nil : "Planned at the same time"))
        return rows
    }
    private func still(_ p: PeriodProgress) -> Bool { [p.finished, p.onTime, p.late, p.postponed, p.carriedOver, p.missed, p.skipped, p.added].allSatisfy(\.isEmpty) }
    /// Days to come have not gone well or badly yet, so they have no such part until something there is done.
    func wentTitle(_ r: ProgressReport) -> String? {
        let p = r.current, coming = p.start > today
        return coming && still(p) ? nil : coming || today <= p.end ? "So far" : "How it went"
    }
    /// One sentence for a new library, in place of a column of zeros.
    func wentNone(_ r: ProgressReport) -> String? {
        let p = r.current
        guard wentTitle(r) != nil, still(p), !r.enoughData else { return nil }
        return "Nothing finished or moved" + (today <= p.end ? " yet." : ".")
    }
    func wentRows(_ r: ProgressReport) -> [ProgressRow] {
        guard wentTitle(r) != nil, wentNone(r) == nil else { return [] }
        let p = r.current, settled = p.onTime.count + p.late.count, unplanned = Set(p.finished).subtracting(p.planned).count
        func note(_ what: String, _ more: String? = nil) -> String? {
            let parts = [more, changeText(r, what)].compactMap(\.self)
            return parts.isEmpty ? nil : parts.joined(separator: " · ")
        }
        let rows = [
            ProgressRow(what: "finished", label: "Finished", count: p.finished.count, note: note("finished", unplanned > 0 ? "\(unplanned) not planned" : nil)),
            ProgressRow(what: "onTime", label: "On time", count: p.onTime.count,
                        note: settled == 0 ? "No deadlines \(called(r.period, p.start, p.end))" : note("onTime", "\(p.onTimePercent ?? 0)% of \(counted(settled, "deadline"))")),
            ProgressRow(what: "late", label: "Late", count: p.late.count, alert: true),
            ProgressRow(what: "postponed", label: "Postponed", count: p.postponed.count, note: note("postponed", p.postponedOften.isEmpty ? nil : "\(p.postponedOften.count) moved twice or more")),
            ProgressRow(what: "carriedOver", label: "Carried over", count: p.carriedOver.count, note: note("carriedOver")),
            ProgressRow(what: "missed", label: "Missed repeats", count: p.missed.count, note: note("missed")),
            ProgressRow(what: "skipped", label: "Skipped", count: p.skipped.count),
            ProgressRow(what: "added", label: "Added on the day", count: p.added.count, note: "Not in the percentage")
        ]
        return rows.filter { $0.count > 0 || !["missed", "skipped", "added"].contains($0.what) }
    }

    func timeText(_ r: ProgressReport, narrowed: Bool) -> String {
        let p = r.current, total = p.minutes + p.minutesAhead + p.privateMinutes
        if total == 0 { return "No time was planned" }
        guard p.days.count == 1, let day = p.days.first, !narrowed else { return "\(total.durationLabel) planned" }
        if day.closed { return "\(total.durationLabel) planned on a day off" }
        return "\(total.durationLabel) planned" + (day.capacity.map { " of \($0.durationLabel)" } ?? ". Capacity not set")
    }
    /// The comparison only reaches as far as the period does.
    func timeChange(_ r: ProgressReport) -> String? {
        changeText(r, "minutes").map { r.current.partial && r.current.days.count > 1 ? "\(r.current.minutes.durationLabel) so far, \($0.prefix(1).lowercased() + $0.dropFirst())" : $0 }
    }
    /// What stands in place of the chart of planned and done, or nil when there is one.
    func trendNone(_ r: ProgressReport) -> String? {
        r.current.days.allSatisfy(\.planned.isEmpty) ? "Nothing was planned on these days." : r.enoughData ? nil : "Not enough data yet."
    }
    func roomText(_ day: DayProgress) -> String {
        day.room.map { "\($0.date.dayName) has \($0.free.durationLabel) free" } ?? "No day in the next two weeks has room for it"
    }
}

// MARK: What is behind a number

struct ProgressBehind {
    struct Group: Identifiable { let title: String; let ids: [String]; var plans = false; var none: String?; var id: String { title } }
    var groups = [Group]()
    var days = [DayProgress]()
    var pairs = [ProgressConflict]()
    var day: DayProgress?
    var count: Int { groups.reduce(0) { $0 + $1.ids.count } + days.count + pairs.count }

    init(_ what: String, _ r: ProgressReport) {
        let p = r.current, now = r.now, part = what.split(separator: ":", maxSplits: 1).map(String.init), key = part.count > 1 ? part[1] : ""
        func list(_ title: String, _ ids: [String], plans: Bool = false, none: String? = nil) { groups.append(Group(title: title, ids: ids, plans: plans, none: none)) }
        func halves(_ planned: [String], _ done: [String]) {
            let there = Set(done)
            list("Not done", planned.filter { !there.contains($0) }, plans: true)
            list("Done", done)
        }
        switch part[0] {
        case "planned": halves(p.planned, p.done)
        case "ahead": list("On the days to come", p.ahead, plans: true, none: "Nothing left here.")
        case "remaining": list("Still to do", p.remaining, plans: true, none: "Nothing left here.")
        case "overdue": list("Past their deadline or date", now?.overdue ?? [], plans: true, none: "Nothing is overdue.")
        case "coming": list("Next 7 days", now?.coming ?? [], plans: true, none: "No deadlines in the next 7 days.")
        case "yesterday": list("Not done yesterday", now?.carriedOver ?? [], plans: true, none: "Nothing left here.")
        case "conflicts": pairs = p.conflicts
        case "repeated": pairs = p.repeatedConflicts
        case "finished":
            let planned = Set(p.planned)
            list("Planned", p.finished.filter(planned.contains))
            list("Not planned", p.finished.filter { !planned.contains($0) })
        case "onTime": list("Done by the deadline", p.onTime, none: "Nothing here.")
        case "late": list("After the deadline", p.late, plans: true, none: "Nothing here.")
        case "postponed":
            let often = Set(p.postponedOften)
            list("Moved twice or more", p.postponed.filter(often.contains), plans: true)
            list("Moved once", p.postponed.filter { !often.contains($0) }, plans: true)
        case "carriedOver": list("Not done on their day", p.carriedOver, plans: true, none: "Nothing here.")
        case "missed": list("Not done on their date", p.missed, none: "Nothing here.")
        case "skipped": list("Skipped", p.skipped, none: "Nothing here.")
        case "added": list("Given a day after it began", p.added, plans: true, none: "Nothing here.")
        case "overloaded": days = p.days.filter { p.overloaded.contains($0.date) }
        case "busiest": days = p.busiest.compactMap { date in p.days.first { $0.date == date } }
        case "days": days = p.days
        case "day":
            guard let d = p.days.first else { break }
            day = d
            halves(d.planned, d.done)
            list("Added on the day", d.added.filter { !d.finished.contains($0) }, plans: true)
            list("Finished without a plan", d.finished.filter { !d.planned.contains($0) })
        default:
            if let share = (part[0] == "list" ? p.byList : p.byPriority).first(where: { $0.key ?? "" == key }) { halves(share.planned, share.done) }
        }
    }
    /// The title of the page. A list is named by the screen, which knows it.
    static func title(_ what: String) -> String {
        let part = what.split(separator: ":", maxSplits: 1).map(String.init)
        return switch part[0] {
        case "planned": "Planned"
        case "ahead": "Planned ahead"
        case "remaining": "Remaining"
        case "overdue": "Overdue"
        case "coming": "Coming deadlines"
        case "yesterday": "Left from yesterday"
        case "conflicts": "Conflicts"
        case "repeated": "Repeated conflicts"
        case "finished": "Finished"
        case "onTime": "On time"
        case "late": "Late"
        case "postponed": "Postponed"
        case "carriedOver": "Carried over"
        case "missed": "Missed repeats"
        case "skipped": "Skipped"
        case "added": "Added on the day"
        case "overloaded": "Overloaded days"
        case "busiest": "Busiest days"
        case "days": "Each day"
        case "day": part.last?.planDate?.label("EEEE d MMM") ?? "Day"
        case "priority": priorityName(part.count > 1 ? part[1] : nil)
        default: "Tasks"
        }
    }
}

// MARK: The page

/// A number that opens its items. With none there is nothing to open.
struct NumberRow: View {
    let label, count: String
    var note: String?
    var alert: String?
    var open: (() -> Void)?
    var body: some View {
        if let open { Button(action: open) { row }.buttonStyle(.plain).accessibilityElement(children: .combine) }
        else { row.accessibilityElement(children: .combine) }
    }
    private var row: some View {
        HStack(spacing: 10) {
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 6) {
                    Text(label)
                    if let alert { Image(systemName: alert).iconFont(14).foregroundStyle(Color.signal).accessibilityHidden(true) }
                }
                if let note { LengthText(note).font(.type(.bodySm)).foregroundStyle(Color.muted) }
            }.multilineTextAlignment(.leading)
            Spacer(minLength: 0)
            LengthText(count).font(.type(.titleMd)).monospacedDigit().foregroundStyle(open == nil ? Color.muted : .ink)
            Image(systemName: "chevron.right").iconFont(13, weight: .semibold).foregroundStyle(Color.muted).opacity(open == nil ? 0 : 1).accessibilityHidden(true)
        }.padding(.horizontal, 14).padding(.vertical, 8).frame(minHeight: 52).contentShape(Rectangle())
    }
}
private struct Hint: View {
    let text: String
    init(_ text: String) { self.text = text }
    var body: some View { LengthText(text).font(.type(.bodySm)).foregroundStyle(Color.muted).fixedSize(horizontal: false, vertical: true) }
}

struct ProgressScreen: View {
    @Environment(Planner.self) private var model
    @Environment(\.scenePhase) private var phase
    @Environment(\.dynamicTypeSize) private var textSize
    @State private var ask: ProgressRequest
    /// The last days that were answered. They stay on screen, faded, until the new ones are.
    @State private var answered: ProgressRequest
    @State private var filtering = false
    @State private var choosing = false
    @State private var priorities = false
    private let page: ProgressRequest
    init(_ ask: ProgressRequest) { page = ask; _ask = State(initialValue: ask); _answered = State(initialValue: ask) }
    private struct Reading: Hashable { let ask: ProgressRequest; let change: Int }

    private var narrowed: Bool { ask.listId != nil || ask.tag != nil || ask.priority != nil }
    var body: some View {
        let fresh = model.progress(ask), answer = fresh ?? model.progress(answered)
        ScrollView {
            VStack(alignment: .leading, spacing: 10) {
                PageBar(back: model.backTitle(.progress(page)), title: "My progress") { BarButton(title: "Filter") { filtering = true } }
                period
                if narrowed { filters }
                Group {
                    if let r = answer?.progress { report(r) }
                    else if let answer { Text(answer.error ?? "This can’t be shown.").foregroundStyle(Color.muted) }
                    else { ProgressView().frame(maxWidth: .infinity).padding(.top, 60) }
                }.opacity(fresh == nil && answer != nil ? 0.45 : 1).disabled(fresh == nil)
            }.padding(.horizontal, 20).padding(.bottom, 32)
        }.foregroundStyle(Color.ink).background(Color.paper)
            .task(id: Reading(ask: ask, change: model.changes)) {
                await model.readProgress(ask)
                if model.progress(ask) != nil { answered = ask }
            }
            .onChange(of: model.state.unlocked) { if !model.state.unlocked { filtering = false; ask = model.publicOnly(ask) } }
            .sheet(isPresented: $filtering) { filter.privacyShield(phase) }
            .sheet(isPresented: $choosing) {
                VStack {
                    DatePicker("Choose a date", selection: Binding { model.days(ask).0.planDate ?? model.now } set: { ask = model.jumped(ask, to: $0); choosing = false }, displayedComponents: .date)
                        .datePickerStyle(.graphical).environment(\.calendar, model.calendar)
                }.padding().presentationDetents([.medium, .large])
            }
    }

    // Which days, and what they are held against.
    @ViewBuilder private var period: some View {
        Picker("Period", selection: Binding { ask.period } set: { ask = model.switched(ask, to: $0) }) {
            ForEach(PlanPeriod.allCases, id: \.self) { Text($0.rawValue).tag($0.rawValue.lowercased()) }
        }.pickerStyle(.segmented).frame(minHeight: 42)
        if ask.period == "custom" {
            VStack(spacing: 4) { DayRange(start: $ask.start, end: $ask.end) }
                .onChange(of: ask.start) { limit(ask.start, $ask.end) }.onChange(of: ask.end) { limit(ask.start, $ask.end) }
        } else {
            HStack(spacing: 4) {
                arrow("chevron.left", "Previous \(ask.period)", -1)
                Button { choosing = true } label: { Text(model.title(ask)).typeStyle(.headlineSm).multilineTextAlignment(.center).frame(maxWidth: .infinity, minHeight: 44).contentShape(Rectangle()) }
                    .accessibilityHint("Choose a date")
                arrow("chevron.right", "Next \(ask.period)", 1)
            }.foregroundStyle(Color.ink)
        }
        if let against = model.against(ask) {
            if ask.period == "week" || ask.period == "month" { Hint("Compared with \(against)").frame(maxWidth: .infinity) }
            else {
                Menu {
                    let (start, end) = model.days(ask)
                    if let first = start.planDate, let last = end.planDate {
                        choice(model.previous(ask, first, last), "previous")
                        if ask.period == "day" { choice("the same weekday a week earlier", "lastWeek") } else { choice("dates you choose", "custom") }
                    }
                } label: {
                    HStack(spacing: 4) { Text("Compared with \(against)"); Image(systemName: "chevron.up.chevron.down").iconFont(11).accessibilityHidden(true) }
                        .font(.type(.bodySm)).foregroundStyle(Color.blueInk).frame(maxWidth: .infinity, minHeight: 44).contentShape(Rectangle())
                }
                if ask.against == "custom" {
                    DayRange(start: $ask.againstStart, end: $ask.againstEnd)
                        .onChange(of: ask.againstStart) { limit(ask.againstStart, $ask.againstEnd) }.onChange(of: ask.againstEnd) { limit(ask.againstStart, $ask.againstEnd) }
                }
            }
        }
    }
    private func arrow(_ icon: String, _ name: String, _ by: Int) -> some View {
        Button { ask = model.stepped(ask, by) } label: { Image(systemName: icon).iconFont(17).frame(width: 44, height: 44).contentShape(Rectangle()) }.accessibilityLabel(name)
    }
    private func choice(_ name: String, _ against: String) -> some View {
        Button {
            let (start, end) = model.days(ask)
            guard ask.against != against, let first = start.planDate, let last = end.planDate else { return }
            let length = (model.calendar.dateComponents([.day], from: first, to: last).day ?? 0) + 1
            ask.againstStart = against == "custom" ? Dates.day(first.daysLater(-length)) : nil
            ask.againstEnd = against == "custom" ? Dates.day(first.daysLater(-1)) : nil
            ask.against = against
        } label: { if ask.against == against { Label(name.capitalizedFirst, systemImage: "checkmark") } else { Text(name.capitalizedFirst) } }
    }
    /// Up to a year at once.
    private func limit(_ start: String?, _ end: Binding<String?>) {
        guard let last = start?.planDate?.daysLater(365), let now = end.wrappedValue, now > Dates.day(last) else { return }
        end.wrappedValue = Dates.day(last)
    }

    private var filters: some View {
        Wrap {
            if let list = ask.listId { off(model.state.folder(list)?.name ?? "List") { ask.listId = nil } }
            if let tag = ask.tag { off("#\(tag)") { ask.tag = nil } }
            if let priority = ask.priority { off(priorityName(priority)) { ask.priority = nil } }
        }
    }
    private func off(_ name: String, _ clear: @escaping () -> Void) -> some View {
        Button(action: clear) { HStack(spacing: 6) { Text(name); Image(systemName: "xmark").iconFont(11, weight: .semibold) }.chip(active: true).frame(minHeight: 44).contentShape(Rectangle()) }
            .accessibilityLabel("Remove filter: \(name)")
    }
    private var filter: some View {
        NavigationStack {
            Form {
                ScopeFields(list: $ask.listId, tag: $ask.tag, priority: $ask.priority)
                if narrowed { Button("Clear") { ask.listId = nil; ask.tag = nil; ask.priority = nil } }
            }.scrollContentBackground(.hidden).background(Color.paper)
                .navigationTitle("Filter").navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { filtering = false } } }
        }.font(.bodyText()).foregroundStyle(Color.ink).tint(.blueInk).presentationDetents([.medium, .large])
    }

    private func open(_ what: String) { model.path.append(.progressTasks(what, ask)) }
    private func rows(_ rows: [ProgressRow]) -> some View {
        Panel(rows) { row in
            NumberRow(label: row.label, count: String(row.count), note: row.note, alert: row.alert && row.count > 0 ? "flag.fill" : nil, open: row.count > 0 ? { open(row.what) } : nil)
        }
    }
    @ViewBuilder private func report(_ r: ProgressReport) -> some View {
        let p = r.current
        done(r)
        ForEach(model.dataNotes(r), id: \.self) { Hint($0) }
        rows(model.openRows(r))
        if let title = model.wentTitle(r) {
            Text(title).sectionLabel().padding(.top, 14)
            if let none = model.wentNone(r) { Hint(none) } else { rows(model.wentRows(r)) }
        }
        Text("Planned time").sectionLabel().padding(.top, 14)
        time(r)
        if r.period != "day" {
            Text("Planned and done").sectionLabel().padding(.top, 14)
            if let none = model.trendNone(r) { Hint(none) }
            else { DoneBars(parts: DonePart.parts(p.days, today: Dates.day(model.now)), unit: p.days.count > 31 ? "week" : "day").padding(14).surface() }
        }
        if !p.byList.isEmpty || !p.byPriority.isEmpty { shares(p) }
        if !r.goals.isEmpty {
            Text("Goals").sectionLabel().padding(.top, 14)
            Panel(r.goals) { goal in Button { model.path.append(.goal(goal.id)) } label: { GoalSummary(goal: goal).padding(14).contentShape(Rectangle()) }.buttonStyle(.plain) }
        }
        VStack(alignment: .leading, spacing: 4) {
            if !r.deleted.isEmpty { Hint("\(counted(r.deleted.count, "item")) here \(r.deleted.count == 1 ? "is" : "are") in Recently Deleted.") }
            Hint("Archived lists stay in past days. Tasks deleted for good are not counted.")
        }.padding(.top, 14)
    }

    private func done(_ r: ProgressReport) -> some View {
        let p = r.current
        // Beside large text the ring would leave room for a word or two on a line.
        let layout = textSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 12)) : AnyLayout(HStackLayout(spacing: 18))
        let row = layout {
            if let percent = p.percent { CompletionRing(percent: percent) }
            VStack(alignment: .leading, spacing: 4) {
                if !p.planned.isEmpty { Text("\(p.done.count) of \(p.planned.count) done").typeStyle(.headlineMd) }
                Text(model.doneText(p)).font(.type(p.planned.isEmpty ? .titleMd : .bodyMd))
                if let change = model.changeText(r, "done") { Text(change).font(.type(.bodyMd)).foregroundStyle(Color.muted) }
            }.multilineTextAlignment(.leading)
        }.frame(maxWidth: .infinity, alignment: .leading).padding(14).contentShape(Rectangle())
        return Group {
            if p.planned.isEmpty { row.accessibilityElement(children: .combine) }
            else { Button { open("planned") } label: { row }.buttonStyle(.plain).accessibilityElement(children: .combine) }
        }.surface()
    }

    private func time(_ r: ProgressReport) -> some View {
        let p = r.current, today = Dates.day(model.now), single = p.days.count == 1 ? p.days.first : nil
        // The work of these days can still move.
        let ahead = Array(p.days.filter { $0.over > 0 && $0.date >= today }.prefix(3))
        return VStack(spacing: 0) {
            VStack(alignment: .leading, spacing: 4) {
                LengthText(model.timeText(r, narrowed: narrowed)).font(.type(.titleMd))
                if let change = model.timeChange(r) { Hint(change) }
                if let single { DayPicture(date: single.date, period: p, narrowed: narrowed) }
                else if p.days.contains(where: { $0.load > 0 }) {
                    Group {
                        if p.days.count <= 14 { LoadBars(days: p.days, today: today, narrowed: narrowed) { open("day:\($0)") } }
                        else if p.days.count <= 62 { LoadMap(days: p.days, today: today, narrowed: narrowed) { open("day:\($0)") } }
                        else { WeekBars(weeks: p.days.weeks, narrowed: narrowed) }
                    }.padding(.top, 10)
                }
            }.frame(maxWidth: .infinity, alignment: .leading).padding(14)
            ForEach(ahead) { day in Divider(); OverRow(title: "\(day.date == today ? "Today" : day.date.dayName) is over by \(day.over.durationLabel)", day: day) }
            if p.overloaded.count > ahead.count { Divider(); NumberRow(label: "Overloaded days", count: String(p.overloaded.count), note: model.changeText(r, "overloaded")) { open("overloaded") } }
            if single == nil, !p.busiest.isEmpty { Divider(); NumberRow(label: "Busiest days", count: String(p.busiest.count), note: p.busiest.map(\.dayName).joined(separator: ", ")) { open("busiest") } }
            if !p.repeatedConflicts.isEmpty { Divider(); NumberRow(label: "Repeated conflicts", count: String(p.repeatedConflicts.count), note: "The same two tasks on two days or more") { open("repeated") } }
            if single == nil, p.days.contains(where: { $0.load > 0 }) { Divider(); NumberRow(label: "Each day", count: "") { open("days") } }
            if p.privateCount > 0 { Divider(); PrivateRow(count: p.privateCount, minutes: p.privateMinutes) }
        }.surface()
    }

    @ViewBuilder private func shares(_ p: PeriodProgress) -> some View {
        let shares = priorities ? p.byPriority : p.byList, most = shares.map(\.minutes).max() ?? 0
        Text(priorities ? "Planned time by priority" : "Planned time by list").sectionLabel().padding(.top, 14)
        Picker("Planned time by", selection: $priorities) { Text("Lists").tag(false); Text("Priorities").tag(true) }.pickerStyle(.segmented).frame(minHeight: 42)
        VStack(spacing: 0) {
            ForEach(shares, id: \.key) { share in
                if share.key != shares.first?.key { Divider() }
                let list = model.state.folder(share.key)
                VStack(spacing: 0) {
                    NumberRow(label: priorities ? priorityName(share.key) : share.key == nil ? "Inbox" : list?.name ?? "Deleted list", count: share.minutes.durationLabel,
                              note: "\(share.done.count) of \(share.planned.count) done" + (!priorities && list?.archived == true ? " · Archived" : "")) { open((priorities ? "priority:" : "list:") + (share.key ?? "")) }
                    if most > 0 { Meter(share: Double(share.minutes) / Double(most), color: .blueInk).padding(.horizontal, 14).padding(.bottom, 12) }
                }
            }
        }.surface()
    }
}

/// Time of Private tasks, without their names. A tap asks for the lock.
private struct PrivateRow: View {
    @Environment(Planner.self) private var model
    let count, minutes: Int
    var body: some View { NumberRow(label: counted(count, "private task"), count: minutes.durationLabel) { Task { await model.unlock() } } }
}
/// A day with too much on it, the day that has room, and the way to move some of it.
private struct OverRow: View {
    @Environment(Planner.self) private var model
    let title: String
    let day: DayProgress
    var body: some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) { LengthText(title); Hint(model.roomText(day)) }.accessibilityElement(children: .combine)
            Spacer(minLength: 8)
            Button { model.moveWork(on: day.date) } label: { Text("Move work").font(.type(.labelLg)).foregroundStyle(Color.blueInk).frame(minHeight: 44).contentShape(Rectangle()) }
                .accessibilityHint(day.date.dayName)
        }.padding(.horizontal, 14).padding(.vertical, 8).frame(minHeight: 56)
    }
}

// MARK: The page behind a number

struct ProgressTasksScreen: View {
    @Environment(Planner.self) private var model
    let what: String
    let asked: ProgressRequest
    private struct Reading: Hashable { let ask: ProgressRequest; let change: Int }
    private var date: String? { what.hasPrefix("day:") ? String(what.dropFirst(4)) : nil }
    /// A single day is a page of its own, whatever period it was opened from.
    private var ask: ProgressRequest { date.map { ProgressRequest(period: "day", date: $0, listId: asked.listId, tag: asked.tag, priority: asked.priority) } ?? asked }

    var body: some View {
        let answer = model.progress(ask)
        ScrollView {
            VStack(alignment: .leading, spacing: 10) {
                PageBar(back: model.backTitle(.progressTasks(what, asked)), title: "") { EmptyView() }
                Text(title).typeStyle(.headlineLg).fixedSize(horizontal: false, vertical: true).accessibilityAddTraits(.isHeader)
                if let subtitle { Text(subtitle).foregroundStyle(Color.muted) }
                if let r = answer?.progress { content(r, ProgressBehind(what, r)) }
                else if let error = answer?.error { Text(error).foregroundStyle(Color.muted) }
            }.padding(.horizontal, 20).padding(.bottom, 32)
        }.foregroundStyle(Color.ink).background(Color.paper)
            .task(id: Reading(ask: ask, change: model.changes)) { await model.readProgress(ask) }
    }
    private var title: String {
        guard what.hasPrefix("list:") else { return ProgressBehind.title(what) }
        let id = String(what.dropFirst(5))
        return id.isEmpty ? "Inbox" : model.state.folder(id)?.name ?? "Deleted list"
    }
    private var subtitle: String? {
        let parts = [date == nil ? model.title(ask) : nil, model.state.folder(ask.listId)?.name, ask.tag.map { "#\($0)" }, ask.priority.map(priorityName)].compactMap(\.self)
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }
    @ViewBuilder private func content(_ r: ProgressReport, _ behind: ProgressBehind) -> some View {
        let p = r.current, finished = Set(p.finished + p.done + p.onTime), today = Dates.day(model.now)
        if let day = behind.day {
            VStack(alignment: .leading, spacing: 4) {
                LengthText("\(day.load.durationLabel) planned" + (day.closed ? " on a day off" : day.capacity.map { " of \($0.durationLabel)" } ?? ". Capacity not set")).font(.type(.titleMd))
                if day.approximate { Hint("Based on current dates") }
            }.frame(maxWidth: .infinity, alignment: .leading).padding(14).surface()
            if day.over > 0 {
                if day.date >= today { OverRow(title: "Over by \(day.over.durationLabel)", day: day).surface() }
                else { Fact(icon: "exclamationmark.circle", text: "Over by \(day.over.durationLabel)", color: .signal) }
            }
        }
        ForEach(behind.groups) { group in ItemPanel(title: group.title, ids: group.ids, none: group.none, plans: group.plans, finished: finished) }
        if !behind.days.isEmpty {
            Panel(behind.days) { d in
                let note = [d.closed ? "Day off" : d.capacity.map { "Capacity \($0.durationLabel)" } ?? "Capacity not set", d.over > 0 ? "Over by \(d.over.durationLabel)" : nil,
                            d.planned.isEmpty ? nil : "\(d.done.count) of \(d.planned.count) done"].compactMap(\.self).joined(separator: " · ")
                NumberRow(label: d.date.dayName, count: d.load.durationLabel, note: note, alert: d.over > 0 ? "exclamationmark.circle" : nil) { model.path.append(.progressTasks("day:\(d.date)", asked)) }
            }
        }
        ForEach(behind.pairs, id: \.self) { pair in
            Hint(pair.dates.prefix(5).map(\.dayName).joined(separator: ", ") + (pair.dates.count > 5 ? " and \(pair.dates.count - 5) more" : "")).padding(.top, 8)
            VStack(spacing: 0) {
                ItemLine(id: pair.first, plans: true, done: finished.contains(pair.first))
                Divider()
                ItemLine(id: pair.second, plans: true, done: finished.contains(pair.second))
            }.surface()
        }
        if let day = behind.day {
            if day.privateCount > 0 { PrivateRow(count: day.privateCount, minutes: day.privateMinutes).surface() }
            PageLink(title: "Open in Plan", icon: "calendar") {
                model.planFocus = PlanFocus(period: .day, date: day.date.planDate)
                model.tab = .plan
                model.path = []
            }.surface()
        }
        if ["conflicts", "repeated"].contains(what), behind.pairs.isEmpty { Hint("No conflicts.") }
        if behind.day == nil, behind.groups.isEmpty, behind.days.isEmpty, behind.pairs.isEmpty, !["conflicts", "repeated"].contains(what) { Hint("Nothing here.") }
    }
}

// MARK: Moving work

extension Planner {
    /// Opens the ways to move work off a day that is too full. Nothing moves by itself.
    func moveWork(on date: String) { modal = .moveWork(date) }
    /// The work of a day that can go to another one.
    func movable(_ date: String) -> [PlanEvent] {
        guard let day = date.planDate else { return [] }
        return report(day, day).days.first?.events.filter { $0.kind == "block" && !$0.locked && !$0.done && $0.block != nil } ?? []
    }
    /// Opens the block with the new day filled in. Save moves it.
    func move(_ event: PlanEvent, to date: String?) {
        guard var block = event.block else { return }
        if let date { block.date = date; block.epochMillis = nil }
        modal = .block(event.taskId, block, event.occurrenceId)
    }
}
struct MoveWorkSheet: View {
    @Environment(Planner.self) private var model
    @Environment(\.dismiss) private var dismiss
    let date: String
    private struct Reading: Hashable { let change: Int }
    var body: some View {
        let ask = ProgressRequest(period: "day", date: date), day = model.progress(ask)?.progress?.current.days.first
        NavigationStack {
            Form {
                if let day {
                    Section {
                        LengthText(day.over > 0 ? "\(date.dayName) is over by \(day.over.durationLabel)" : "\(date.dayName) has room again").font(.type(.titleMd))
                        if day.over > 0 { LengthText(model.roomText(day)).foregroundStyle(Color.muted) }
                    }
                    Section {
                        ForEach(model.movable(date)) { event in
                            Button { model.move(event, to: day.room?.date) } label: {
                                HStack {
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(model.state.item(event.taskId)?.title ?? "Work").foregroundStyle(Color.ink)
                                        Text(event.chipStart(model.state.settings.timeFormat)).font(.type(.bodySm)).foregroundStyle(Color.muted)
                                    }.multilineTextAlignment(.leading)
                                    Spacer(minLength: 8)
                                    LengthText(event.minutes.durationLabel).foregroundStyle(Color.muted)
                                }.frame(minHeight: 44).contentShape(Rectangle())
                            }.accessibilityElement(children: .combine)
                        }
                    } header: { Text("Choose what to move").sectionLabel().textCase(nil) } footer: { Text("You see the new day before it is saved.").font(.type(.bodySm)).foregroundStyle(Color.muted) }
                }
            }.scrollContentBackground(.hidden).background(Color.paper)
                .navigationTitle("Move work").navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }.task(id: model.changes) { await model.readProgress(ask) }
    }
}
