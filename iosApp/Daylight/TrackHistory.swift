import SwiftUI

/// One date of a tracker. `share` is the percentage of that day's goal.
struct TrackerDay: Decodable, Equatable, Sendable {
    let day, state: String
    let entries: Int
    let amount: Double
    var share: Int?
}
struct TrackerMonth: Decodable, Equatable, Sendable {
    /// Days with a log in all, whether or not they were in a row.
    struct Milestones: Decodable, Equatable, Sendable {
        struct Mark: Decodable, Equatable, Sendable { let days: Int; let on: String }
        let days: Int
        let reached: [Mark]
        let next: Int
    }
    let month, unit: String
    let days: [TrackerDay]
    /// nil while they are off.
    var milestones: Milestones?
}
struct TrackerDayEntries: Decodable, Sendable { let day: TrackerDay; let entries: [TrackEntry] }

extension ProgressReader {
    func trackerMonth(_ id: String, _ month: String) -> TrackerMonth? {
        struct Reply: Decodable { let month: TrackerMonth }
        return (try? JSONDecoder().decode(Reply.self, from: Data(store.trackerMonth(trackerId: id, month: month).utf8)))?.month
    }
    func trackerDay(_ id: String, _ date: String) -> TrackerDayEntries? {
        try? JSONDecoder().decode(TrackerDayEntries.self, from: Data(store.trackerDay(trackerId: id, date: date).utf8))
    }
}
extension Planner {
    /// A month such as "2026-12" of a tracker, or nil until it was read.
    func trackerMonth(_ id: String, _ month: String) -> TrackerMonth? { book.last("month \(id) \(month)", unlocked: state.unlocked) }
    func readTrackerMonth(_ id: String, _ month: String) async {
        let reader = ProgressReader(store: store)
        await book.read("month \(id) \(month)", self) { reader.trackerMonth(id, month) }
    }
    func trackerDay(_ id: String, _ date: String) -> TrackerDayEntries? { book.last("day \(id) \(date)", unlocked: state.unlocked) }
    func readTrackerDay(_ id: String, _ date: String) async {
        let reader = ProgressReader(store: store)
        await book.read("day \(id) \(date)", self) { reader.trackerDay(id, date) }
    }
}

/// The states of a day with their words, in the order of the legend. Each has a sign of its own beside its colour.
enum DayState: String, CaseIterable {
    case met, logged, missed, over, excused, none
    init(_ day: TrackerDay?) { self = day.flatMap { DayState(rawValue: $0.state) } ?? .none }
    var words: String {
        switch self {
        case .met: "Goal met"
        case .logged: "Logged"
        case .missed: "Goal missed"
        case .over: "Over the goal"
        case .excused: "Excused"
        case .none: "Nothing logged"
        }
    }
    var icon: String? {
        switch self {
        case .met: "checkmark"
        case .logged: "circle.fill"
        case .missed: "minus"
        case .over: "arrow.up"
        case .excused, .none: nil
        }
    }
}
extension Tracker {
    /// What was logged on a day, in the unit of this tracker: "1.25 L", "20 pages" or "3 entries".
    func dayAmount(_ day: TrackerDay) -> String {
        let field = fields.first { $0.id == goal?.fieldId } ?? (goal == nil ? logField.flatMap { $0.type == "yesNo" ? nil : $0 } : nil)
        guard let field else { return day.entries == 1 ? "1 entry" : "\(day.entries) entries" }
        return amountText(day.amount, field.quickUnit) + (field.quickUnit.isEmpty ? " " + field.name.lowercased() : "")
    }
    /// "Goal missed, 1.25 L"
    func dayWords(_ day: TrackerDay) -> [String] { [DayState(day).words] + (day.entries > 0 ? [dayAmount(day)] : []) }
}

/// One month as a heatmap. Tapping a date opens its entries.
struct MonthHistory: View {
    @Environment(Planner.self) private var model
    let t: Tracker
    /// Any moment of the month on screen.
    @Binding var month: Date
    var body: some View {
        let cal = model.calendar, today = Dates.day(model.now)
        let first = cal.dateInterval(of: .month, for: month)?.start ?? month
        let view = model.trackerMonth(t.id, first.label("yyyy-MM"))
        let days = Dictionary((view?.days ?? []).map { ($0.day, $0) }) { a, _ in a }
        let gap = (cal.component(.weekday, from: first) - cal.firstWeekday + 7) % 7
        let count = cal.range(of: .day, in: .month, for: first)?.count ?? 30
        let isLast = first.label("yyyy-MM") >= model.now.label("yyyy-MM")
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 0) {
                Text(first.label("MMMM yyyy")).font(.bodyText(16, bold: true)).foregroundStyle(Color.ink).accessibilityAddTraits(.isHeader)
                    .frame(maxWidth: .infinity, alignment: .leading)
                step("Previous month", "chevron.left", first.daysLater(-1))
                step("Next month", "chevron.right", first.daysLater(count)).disabled(isLast)
            }.padding(.leading, 6)
            Grid(horizontalSpacing: 3, verticalSpacing: 3) {
                GridRow {
                    ForEach(0..<7, id: \.self) { n in
                        Text(first.daysLater(n - gap).label("EEEEE")).font(.type(.labelMd)).foregroundStyle(Color.muted).lineLimit(1).minimumScaleFactor(0.5)
                            .frame(maxWidth: .infinity)
                    }
                }.accessibilityHidden(true)
                ForEach(0..<(gap + count + 6) / 7, id: \.self) { week in
                    GridRow {
                        ForEach(0..<7, id: \.self) { n in
                            let place = week * 7 + n - gap
                            if place < 0 || place >= count { Color.clear.gridCellUnsizedAxes(.vertical).accessibilityHidden(true) }
                            else {
                                let date = first.daysLater(place), key = Dates.day(date)
                                DayCell(t: t, date: date, day: days[key], today: key == today, future: key > today) { model.modal = .trackDay(t.id, key) }
                            }
                        }
                    }
                }
            }
            let shown = DayState.allCases.filter { state in state != .none && days.values.contains { $0.state == state.rawValue } }
            if !shown.isEmpty {
                Wrap(spacing: 14) {
                    ForEach(shown, id: \.self) { state in
                        HStack(spacing: 6) {
                            DaySign(state: state, strength: 0.2, tint: t.tint).frame(width: 20, height: 20)
                            Text(state.words).font(.type(.bodySm)).foregroundStyle(Color.muted)
                        }.padding(.vertical, 3).accessibilityElement(children: .combine)
                    }
                }.padding(.horizontal, 6).padding(.top, 6)
            }
            if let all = view?.milestones {
                Divider().padding(.vertical, 8)
                VStack(alignment: .leading, spacing: 2) {
                    Text(all.days == 1 ? "1 day with a log" : "\(all.days) days with a log").font(.bodyText(15, bold: true)).foregroundStyle(Color.ink)
                    Text([all.reached.last.map(reached), "Next at \(all.next)"].compactMap(\.self).joined(separator: " · ")).font(.type(.bodySm)).foregroundStyle(Color.muted)
                }.padding(.horizontal, 6).accessibilityElement(children: .combine)
            }
        }.padding(10).surface()
            .task(id: [first.label("yyyy-MM"), t.id, "\(model.changes)"]) { await model.readTrackerMonth(t.id, first.label("yyyy-MM")) }
    }
    private func reached(_ mark: TrackerMonth.Milestones.Mark) -> String {
        "\(mark.days) reached on " + (mark.on.planDate?.label(mark.on.hasPrefix(model.now.label("yyyy")) ? "d MMM" : "d MMM yyyy") ?? mark.on)
    }
    private func step(_ name: String, _ icon: String, _ to: Date) -> some View {
        Button { month = to } label: { Image(systemName: icon).frame(width: 44, height: 44).contentShape(Rectangle()) }.accessibilityLabel(name)
    }
}

/// The fill and the sign of a state: a check, a dot, a bar or an arrow. Excused days have stripes instead, days without a log nothing.
private struct DaySign: View {
    let state: DayState, strength: Double, tint: Color
    var size: CGFloat = 11
    var body: some View {
        ZStack {
            if state == .excused { Stripes().stroke(Color.muted.opacity(0.35), lineWidth: 1).clipShape(RoundedRectangle(cornerRadius: 6)) }
            else if state != .none { RoundedRectangle(cornerRadius: 6).fill(tint.opacity(strength)) }
            if let icon = state.icon { StateIcon(icon: icon, size: size) }
        }
    }
}
private struct StateIcon: View {
    let icon: String, size: CGFloat
    var body: some View { Image(systemName: icon).font(.system(size: icon == "circle.fill" ? size * 0.5 : size, weight: .bold)).foregroundStyle(Color.ink).frame(height: size) }
}
private struct Stripes: Shape {
    func path(in rect: CGRect) -> Path {
        var path = Path()
        for x in stride(from: rect.minX - rect.height, to: rect.maxX, by: 5) {
            path.move(to: CGPoint(x: x, y: rect.maxY))
            path.addLine(to: CGPoint(x: x + rect.height, y: rect.minY))
        }
        return path
    }
}

private struct DayCell: View {
    let t: Tracker, date: Date, day: TrackerDay?, today: Bool, future: Bool
    let open: () -> Void
    private var words: String {
        ([date.label("EEEE d MMMM")] + (today ? ["Today"] : []) + (future ? [] : day.map(t.dayWords) ?? [])).joined(separator: ", ")
    }
    var body: some View {
        let state = DayState(day)
        // Stronger with more of the goal; without one a log is a log.
        let strength = day?.share.map { 0.08 + 0.27 * Double(min(100, max(0, $0))) / 100 } ?? 0.2
        Button(action: open) {
            VStack(spacing: 1) {
                Text(date.label("d")).font(.type(.labelLg)).monospacedDigit().lineLimit(1).minimumScaleFactor(0.5)
                    .foregroundStyle(future ? Color.muted.opacity(0.7) : Color.ink)
                if let icon = state.icon { StateIcon(icon: icon, size: 11) }
            }.padding(.vertical, 4).frame(maxWidth: .infinity, minHeight: 44)
                .background { DaySign(state: state, strength: strength, tint: t.tint, size: 0) }
                .overlay { if today { RoundedRectangle(cornerRadius: 6).strokeBorder(Color.blueInk, lineWidth: 1.5) } }
                .contentShape(Rectangle())
        }.buttonStyle(.plain).disabled(future).accessibilityLabel(words.inWords).accessibilityHint(future ? "" : "Opens the entries")
    }
}

/// The entries of one date, where one can be opened, changed or deleted.
struct TrackDaySheet: View {
    @Environment(Planner.self) private var model
    @Environment(\.dismiss) private var dismiss
    let id, date: String
    var body: some View {
        let answer = model.trackerDay(id, date), when = date.planDate ?? model.now
        NavigationStack {
            ScrollView {
                if let t = model.state.tracking.item(id), !t.locked, let answer {
                    VStack(alignment: .leading, spacing: 14) {
                        LengthText(t.dayWords(answer.day).joined(separator: " · ")).foregroundStyle(Color.muted)
                        if !answer.entries.isEmpty {
                            VStack(spacing: 0) {
                                ForEach(answer.entries) { entry in
                                    Button { model.modal = .trackLog(LogContext(tracker: t, entry: entry)) } label: { row(t, entry) }.buttonStyle(.plain).disabled(!t.active).accessibilityIdentifier("DayEntry")
                                    if entry.id != answer.entries.last?.id { Divider() }
                                }
                            }.surface()
                        }
                        if t.active {
                            Button { model.modal = .trackLog(LogContext(tracker: t, initialDate: moment(when))) } label: { Text("Log for this day").fullButton() }
                        }
                    }.padding(20)
                }
            }.background(Color.paper)
                .navigationTitle(when.label(date.hasPrefix(model.now.label("yyyy")) ? "EEEE d MMMM" : "EEEE d MMMM yyyy")).navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }.presentationDetents([.medium, .large]).task(id: model.changes) { await model.readTrackerDay(id, date) }
    }
    /// The same time of day on that date, and never in the future.
    private func moment(_ day: Date) -> Date { min(day.at(minute: model.now.minuteOfDay), model.now) }
    private func row(_ t: Tracker, _ entry: TrackEntry) -> some View {
        let words = t.summary(entry.values, model.state.settings.timeFormat)
        return HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 3) {
                LengthText(words.isEmpty ? "Entry" : words).font(.bodyText(16, bold: true)).foregroundStyle(Color.ink)
                Text(Dates.clock(entry.date, model.state.settings.timeFormat) + (entry.history.isEmpty ? "" : " · Edited")).font(.type(.bodySm)).foregroundStyle(Color.muted)
            }.multilineTextAlignment(.leading)
            Spacer(minLength: 0)
            if t.active { Image(systemName: "chevron.right").iconFont(12, weight: .semibold).foregroundStyle(Color.muted).accessibilityHidden(true) }
        }.padding(14).frame(minHeight: 48).contentShape(Rectangle())
    }
}
