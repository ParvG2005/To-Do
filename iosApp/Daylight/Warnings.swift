import SwiftUI

// Two different warnings: work at the same time, and a day with more work than its capacity.

/// Two things at one time, the earlier one first.
struct Clash {
    let first, second: PlanEvent
    /// The one that can move, and the one that is in its way.
    var mine: PlanEvent { first.locked || first.done ? second : first }
    var other: PlanEvent { mine.id == first.id ? second : first }
    static func all(_ day: PlanDay) -> [Clash] {
        let timed = day.events.filter { $0.kind == "block" && !$0.done && $0.busy != nil }.sorted { ($0.segmentStart ?? 0) < ($1.segmentStart ?? 0) }
        return timed.enumerated().flatMap { i, a in timed.dropFirst(i + 1).filter { a.busy!.overlaps($0.busy!) }.map { Clash(first: a, second: $0) } }
            .filter { !$0.mine.locked }
    }
}
extension PlanEvent {
    /// This day's part of the block, in epoch milliseconds.
    var busy: Range<Int64>? {
        guard let from = segmentStart, let to = segmentEnd, from < to else { return nil }
        return from..<to
    }
}
/// A way out of a warning: the move, ready to save, and the sentence that says what it does to the day.
struct Way: Equatable { let title, note: String; let move: MovePreview }
struct Ways: Equatable { var move, shorten: Way? }

extension Planner {
    func warningName(_ event: PlanEvent) -> String { event.locked ? "private work" : state.item(event.taskId)?.title ?? "Task" }
    func clockSpan(_ event: PlanEvent) -> String {
        guard let busy = event.busy else { return "Any time" }
        func at(_ millis: Int64) -> String { Dates.clock(Date(timeIntervalSince1970: Double(millis) / 1000), state.settings.timeFormat) }
        return at(busy.lowerBound) + "–" + at(busy.upperBound)
    }
    /// An overloaded day starts on work that can wait: still ahead, not due that day and not a routine.
    func canWait(_ open: [PlanEvent], on day: String) -> PlanEvent? {
        open.first { event in
            event.occurrenceId == nil && event.start.localDate >= now && deadline(of: event).map { Dates.day($0.localDate) != day } != false
        } ?? open.first
    }
    /// The first move and the shorter length that would clear the warning. Either can be missing.
    func ways(_ day: PlanDay, _ event: PlanEvent, _ clash: Clash?) -> Ways {
        guard let block = event.block, let date = day.date.planDate else { return Ways() }
        let length = block.durationMin, timed = block.time != nil
        var shorter: Int?
        if !timed {}
        else if clash == nil { shorter = length - day.overBy >= 15 ? (length - day.overBy) / 15 * 15 : nil }
        // Only the one that starts first can end before the other starts.
        else if let clash, clash.first.id == event.id, let next = clash.second.busy {
            let room = Int(next.lowerBound - Int64(event.start.localDate.timeIntervalSince1970 * 1000)) / 60_000
            shorter = (15..<max(15, length)).contains(room) ? room / 15 * 15 : nil
        }
        var ways = Ways()
        if let shorter, let move = previewMove(moveOf(event, minutes: shorter)) {
            ways.shorten = Way(title: "Shorten to " + move.block.durationMin.durationLabel, note: move.days.first { $0.date == day.date }?.becomes ?? "", move: move)
        }
        let from = max(date.daysLater(-7), Calendar.current.startOfDay(for: now))
        let days = report(from, date.daysLater(14)).days
        let later = days.filter { $0.date > day.date }, earlier = days.filter { $0.date < day.date }.reversed()
        for plan in (clash == nil ? [] : days.filter { $0.date == day.date }) + later + earlier {
            guard let target = plan.date.planDate else { continue }
            let same = plan.date == day.date
            if !same, plan.isClosed || plan.hasCapacity && plan.minutes + event.minutes > plan.capacity { continue }
            guard let start = timed ? opening(plan, event, target, length, same: same) : target,
                  let move = previewMove(moveOf(event, to: start)), !move.endsLate, move.overlaps.isEmpty else { continue }
            let name = target.label("EEE d MMM"), clock = Dates.clock(start, state.settings.timeFormat)
            let title = same ? "Move to " + clock : !timed || start.minuteOfDay == event.start.localDate.minuteOfDay ? "Move to " + name : "Move to \(name), \(clock)"
            ways.move = Way(title: title, note: move.days.first { $0.date == plan.date }?.becomes ?? "", move: move)
            return ways
        }
        return ways
    }
    /// A free start on `date` inside working hours: the usual time if it is free, then the next one after it, then an earlier one.
    private func opening(_ plan: PlanDay, _ event: PlanEvent, _ date: Date, _ length: Int, same: Bool) -> Date? {
        func minute(_ clock: String) -> Int { let parts = clock.split(separator: ":").compactMap { Int($0) }; return parts.count == 2 ? parts[0] * 60 + parts[1] : 0 }
        let opens = minute(state.settings.workHours?.start ?? "08:00"), closes = minute(state.settings.workHours?.end ?? "22:00")
        let taken = plan.events.filter { $0.kind == "block" && !$0.done && !($0.taskId == event.taskId && $0.block?.id == event.block?.id && $0.occurrenceId == event.occurrenceId) }
            .compactMap(\.busy)
        let usual = event.start.localDate.minuteOfDay
        func free(_ minute: Int) -> Bool {
            let at = date.at(minute: minute), from = Int64(at.timeIntervalSince1970 * 1000)
            return at >= now && !taken.contains { $0.overlaps(from..<from + Int64(max(1, length)) * 60_000) }
        }
        if !same, usual >= opens, usual + length <= closes, free(usual) { return date.at(minute: usual) }
        guard closes - length >= opens else { return nil }
        let quarters = (opens...(closes - length)).filter { $0 % 15 == 0 }
        return (quarters.filter { $0 > usual } + quarters.filter { $0 < usual }).first(where: free).map(date.at)
    }
}

/// One row for each warning of the day. Each opens its cause and the ways out.
struct DayWarnings: View {
    @Environment(Planner.self) var model
    let day: PlanDay
    @State private var all = false
    var body: some View {
        let found = Clash.all(day)
        if !found.isEmpty || day.overBy > 0 {
            let shown = all || found.count <= 3 ? found : Array(found.prefix(2))
            VStack(spacing: 0) {
                ForEach(shown.indices, id: \.self) { i in
                    let clash = shown[i]
                    if i > 0 { Divider() }
                    row("square.on.square", "Overlaps " + model.warningName(clash.other), "\(model.warningName(clash.mine)) · \(model.clockSpan(clash.mine))") {
                        model.modal = .overlap(clash, day.date)
                    }
                }
                if shown.count < found.count {
                    Divider()
                    Button { all = true } label: {
                        Text("\(found.count - shown.count) more overlaps").font(.type(.labelLg)).foregroundStyle(Color.blueInk)
                            .padding(.horizontal, 14).frame(maxWidth: .infinity, minHeight: 48, alignment: .leading).contentShape(Rectangle())
                    }
                }
                if day.overBy > 0 {
                    if !found.isEmpty { Divider() }
                    row("exclamationmark.circle", day.overBy.overText, day.loadText, alert: true) { model.modal = .over(day.date) }
                }
            }.surface()
        }
    }
    private func row(_ icon: String, _ title: String, _ note: String, alert: Bool = false, open: @escaping () -> Void) -> some View {
        Button(action: open) {
            HStack(spacing: 10) {
                Image(systemName: icon).iconFont(18).foregroundStyle(alert ? Color.signal : .ink).frame(width: 24).accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    LengthText(title).font(.type(.labelLg)).foregroundStyle(alert ? Color.signal : .ink)
                    LengthText(note).font(.type(.bodySm)).foregroundStyle(Color.muted)
                }.multilineTextAlignment(.leading)
                Spacer(minLength: 0)
                Image(systemName: "chevron.right").iconFont(12, weight: .semibold).foregroundStyle(Color.muted).accessibilityHidden(true)
            }.padding(.horizontal, 14).padding(.vertical, 8).frame(minHeight: 56).contentShape(Rectangle())
        }.accessibilityElement(children: .combine).accessibilityHint("See choices")
    }
}

/// The cause of a warning and what to do about it: move, shorten or leave it.
struct WarningSheet: View {
    @Environment(Planner.self) var model
    @Environment(\.dismiss) var dismiss
    let date: String
    /// The two that overlap, or nil for a day with too much work.
    var clash: Clash?
    @State private var picked: String?
    @State private var found: (id: String, ways: Ways)?
    var body: some View {
        let day = date.planDate.flatMap { model.report($0, $0).days.first }
        let events = clash.map { [$0.mine, $0.other] } ?? (day?.events ?? []).filter { $0.kind == "block" && $0.minutes > 0 }
        let open = events.filter { !$0.done && !$0.locked }
        let event = open.first { $0.id == picked } ?? (clash == nil ? model.canWait(open, on: date) : open.first)
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    if let day { heading(day) }
                    VStack(spacing: 0) {
                        ForEach(events) { each in
                            if each.id != events.first?.id { Divider().padding(.leading, 48) }
                            row(each, chosen: each.id == event?.id)
                        }
                    }.surface()
                    if let event, let day { choices(event, day) }
                    else { Button { dismiss() } label: { Text("Done").fullButton() } }
                }.padding(20)
            }.background(Color.paper).navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } } }
        }
        // One turn later, so the sheet opens at once and the choices follow.
        .task(id: (event?.id ?? "") + "\(model.state.canUndo)\(day?.minutes ?? 0)") {
            guard let event, let day else { return }
            await Task.yield()
            found = (event.id, model.ways(day, event, clash))
        }
    }
    @ViewBuilder private func heading(_ day: PlanDay) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            if let clash {
                Text("Overlaps " + model.warningName(clash.other)).typeStyle(.headlineMd).accessibilityAddTraits(.isHeader)
                Text("Both are planned at the same time.").font(.type(.bodyMd)).foregroundStyle(Color.muted)
            } else {
                LengthText(day.overBy.overText).typeStyle(.headlineMd).foregroundStyle(Color.signal).accessibilityAddTraits(.isHeader)
                LengthText("\(day.minutes.durationLabel) planned. You set \(day.capacity.durationLabel) for \(weekday)s.").font(.type(.bodyMd))
            }
        }
    }
    private var weekday: String { date.planDate?.label("EEEE") ?? "" }
    @ViewBuilder private func row(_ event: PlanEvent, chosen: Bool) -> some View {
        let fixed = event.done || event.locked, name = model.warningName(event)
        let layout = HStack(spacing: 4) {
            Image(systemName: event.locked ? "lock" : event.done ? "checkmark.circle.fill" : chosen ? "largecircle.fill.circle" : "circle").iconFont(20, weight: .light)
                .foregroundStyle(chosen ? Color.blueInk : Color.muted).frame(width: 44, height: 44).accessibilityHidden(!event.done).accessibilityLabel("Done")
            VStack(alignment: .leading, spacing: 2) {
                Text(name.prefix(1).uppercased() + name.dropFirst()).foregroundStyle(Color.ink)
                Text(model.clockSpan(event)).font(.type(.bodySm)).foregroundStyle(Color.muted)
            }.multilineTextAlignment(.leading)
            Spacer(minLength: 8)
            LengthText(event.minutes.durationLabel).font(.type(.labelLg)).foregroundStyle(Color.muted)
        }.padding(.vertical, 6).padding(.trailing, 14).frame(minHeight: 56).contentShape(Rectangle())
        if fixed { layout.accessibilityElement(children: .combine) }
        else { Button { picked = event.id } label: { layout }.buttonStyle(.plain).accessibilityAddTraits(chosen ? .isSelected : []) }
    }
    @ViewBuilder private func choices(_ event: PlanEvent, _ day: PlanDay) -> some View {
        let ways = found?.id == event.id ? found?.ways : nil
        VStack(alignment: .leading, spacing: 6) {
            if let due = model.deadline(of: event) { Fact(icon: "flag", text: "The deadline stays \(model.shortDay(due)).") }
            if event.occurrenceId != nil { Text("Only this date of the repeating task changes.").font(.type(.bodySm)).foregroundStyle(Color.muted) }
        }
        VStack(spacing: 0) {
            ForEach([ways?.move, ways?.shorten].compactMap(\.self), id: \.title) { way in
                choice(way.title, way.note) { if model.saveMove(event, way.move, scope: event.ownScope) { dismiss() } }
                Divider()
            }
            choice("Choose another time", nil) { model.modal = .shift(event) }
            Divider()
            choice("Leave it", clash != nil ? "Both stay as planned" : "\(weekday) stays over by \(day.overBy.durationLabel)") { dismiss() }
        }.surface()
    }
    private func choice(_ title: String, _ note: String?, _ choose: @escaping () -> Void) -> some View {
        Button(action: choose) {
            VStack(alignment: .leading, spacing: 2) {
                LengthText(title).font(.type(.titleMd)).foregroundStyle(Color.blueInk)
                if let note { LengthText(note).font(.type(.bodySm)).foregroundStyle(Color.muted) }
            }.multilineTextAlignment(.leading).padding(.horizontal, 14).padding(.vertical, 8).frame(maxWidth: .infinity, minHeight: 52, alignment: .leading).contentShape(Rectangle())
        }.buttonStyle(.plain).accessibilityElement(children: .combine)
    }
}
