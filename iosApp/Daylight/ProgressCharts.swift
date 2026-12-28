import SwiftUI

// The pictures of My progress. Each is one sentence to VoiceOver, and nothing in it is told by colour alone.
// A chart is only drawn when it has something to show; the page says so otherwise.

extension [DayProgress] {
    var weeks: [[DayProgress]] { stride(from: 0, to: count, by: 7).map { Array(self[$0..<Swift.min($0 + 7, count)]) } }
}
private extension DayProgress {
    func much(_ narrowed: Bool) -> Int { narrowed ? minutes : load }
}

/// What each picture shows, in words.
@MainActor enum ChartWords {
    static func load(_ days: [DayProgress], narrowed: Bool) -> String {
        "Planned time each day. " + days.map { d in
            "\(d.date.planDate?.label("EEEE d") ?? d.date), \(d.load.durationLabel)" + (d.closed ? "" : d.capacity.map { " of \($0.durationLabel)" } ?? "")
                + (d.over > 0 ? ", over by \(d.over.durationLabel)" : d.closed ? ", day off" : "")
        }.joined(separator: ". ") + "."
    }
    static func weeks(_ weeks: [[DayProgress]], narrowed: Bool) -> String {
        let sums = weeks.map { $0.reduce(0) { $0 + $1.much(narrowed) } }
        guard let least = sums.min(), let most = sums.max(), let at = sums.firstIndex(of: most), let first = weeks[at].first, let last = weeks[at].last else { return "" }
        return "Planned time each week, \(counted(weeks.count, "week")). Between \(least.durationLabel) and \(most.durationLabel) a week. Most from \(span(first.date, last.date))."
    }
    static func map(_ days: [DayProgress], narrowed: Bool) -> String {
        guard let most = days.max(by: { $0.much(narrowed) < $1.much(narrowed) }) else { return "" }
        let over = days.filter { $0.over > 0 }.map { $0.date.planDate?.label("d MMMM") ?? $0.date }
        return "Planned time on \(counted(days.count, "day")). \(days.reduce(0) { $0 + $1.much(narrowed) }.durationLabel) in all, on \(counted(days.count { $0.much(narrowed) > 0 }, "day")). "
            + "Most on \(most.date.planDate?.label("EEEE d MMMM") ?? most.date), \(most.much(narrowed).durationLabel)." + (over.isEmpty ? "" : " Over capacity on \(over.joined(separator: ", ")).")
    }
    static func done(_ parts: [DonePart], _ unit: String) -> String {
        let start = "Planned and done each \(unit). "
        if parts.count <= 14 { return start + parts.map { "\($0.name) \($0.done) of \($0.planned)" }.joined(separator: ". ") + "." }
        guard let best = parts.max(by: { $0.done < $1.done }), let least = parts.map(\.planned).min(), let most = parts.map(\.planned).max() else { return "" }
        return start + "Between \(least) and \(most) planned. Most done on \(best.name), \(best.done) of \(best.planned)."
    }
    static func timeline(_ events: [PlanEvent], _ model: Planner) -> String {
        "The day in order. " + events.sorted { ($0.segmentStart ?? 0) < ($1.segmentStart ?? 0) }.map { e in
            "\(Dates.clock(e.shownStart, model.state.settings.timeFormat)) \(e.locked ? "Private task" : model.state.item(e.taskId)?.title ?? "Work"), \(e.minutes.durationLabel)"
                + (e.done ? ", done" : "") + (e.overlap ? ", overlaps" : "")
        }.joined(separator: ". ") + "."
    }
}
private extension PlanEvent {
    /// Where the part on this day begins.
    var shownStart: Date { segmentStart.map { Date(timeIntervalSince1970: Double($0) / 1000) } ?? start.localDate }
}

private extension View {
    /// Everything inside is drawn for the eye; `said` is what it shows.
    func picture(_ said: String) -> some View {
        accessibilityElement(children: .ignore).accessibilityLabel(said.inWords).accessibilityAddTraits(.isImage)
    }
}

/// How much of what was planned is done. The numbers stand beside it.
struct CompletionRing: View {
    let percent: Int
    private let scale = IconScale()
    init(percent: Int) { self.percent = percent }
    var body: some View {
        ZStack {
            Circle().stroke(Color.tray, lineWidth: 10)
            Circle().trim(from: 0, to: min(1, Double(percent) / 100)).stroke(Color.moss, style: StrokeStyle(lineWidth: 10, lineCap: .round)).rotationEffect(.degrees(-90))
        }.padding(5).frame(width: 84 * scale.value, height: 84 * scale.value).accessibilityHidden(true)
    }
}

/// What a mark in a chart stands for.
private struct Key<Mark: View>: View {
    let text: String
    @ViewBuilder let mark: Mark
    var body: some View {
        HStack(spacing: 6) { mark.frame(width: 12, height: 12); Text(text) }.font(.type(.bodySm)).foregroundStyle(Color.muted)
    }
}
private struct Dashes: Shape {
    func path(in rect: CGRect) -> Path { Path { $0.move(to: CGPoint(x: rect.minX, y: rect.midY)); $0.addLine(to: CGPoint(x: rect.maxX, y: rect.midY)) } }
}
/// The label under a narrow bar. With large text it shrinks rather than wraps: the sentence has it in full.
private struct Under: View {
    let text: String
    var now = false
    var body: some View {
        Text(text).font(.type(now ? .labelMd : .labelSm)).foregroundStyle(now ? Color.blueInk : .muted).lineLimit(1).minimumScaleFactor(0.4).frame(maxWidth: .infinity).padding(.top, 6)
    }
}

/// One piece of a day's bar, in minutes from the bottom.
struct LoadPart: Equatable {
    enum Kind { case planned, other, over }
    let from, to: Int
    let kind: Kind
    /// What fits is blue, the work a filter leaves out is grey, and what goes past the capacity is red from the line on.
    static func of(_ day: DayProgress, narrowed: Bool) -> [LoadPart] {
        let limit = day.capacity.flatMap { $0 > 0 ? $0 : nil } ?? Int.max, mine = narrowed ? day.minutes : day.load
        return [LoadPart(from: 0, to: min(mine, limit), kind: .planned), LoadPart(from: mine, to: min(day.load, limit), kind: .other), LoadPart(from: limit, to: day.load, kind: .over)]
            .filter { $0.to > $0.from }
    }
}

/// One bar for each day, with that day's capacity as a dashed line.
struct LoadBars: View {
    let days: [DayProgress]
    let today: String
    let narrowed: Bool
    let open: (String) -> Void
    var body: some View {
        let top = Double(max(60, days.map(\.load).max() ?? 0, days.compactMap(\.capacity).max() ?? 0)) * 1.08
        let limits = Set(days.compactMap(\.capacity).filter { $0 > 0 })
        let line = StrokeStyle(lineWidth: 1, dash: [4, 4])
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .top, spacing: 0) {
                ForEach(days) { day in
                    VStack(spacing: 0) {
                        Canvas { canvas, size in
                            let scale = size.height / top, wide = min(22, size.width * 0.55), x = (size.width - wide) / 2
                            var bar = canvas
                            bar.clip(to: Path(roundedRect: CGRect(x: x, y: size.height - Double(day.load) * scale, width: wide, height: Double(day.load) * scale + 4), cornerRadius: 4))
                            for part in LoadPart.of(day, narrowed: narrowed) {
                                let color: Color = switch part.kind { case .planned: .blueInk; case .other: .muted.opacity(0.35); case .over: .signal }
                                bar.fill(Path(CGRect(x: x, y: size.height - Double(part.to) * scale, width: wide, height: Double(part.to - part.from) * scale)), with: .color(color))
                            }
                            if let limit = day.capacity, limit > 0 {
                                let y = size.height - Double(limit) * scale
                                canvas.stroke(Path { $0.move(to: CGPoint(x: 0, y: y)); $0.addLine(to: CGPoint(x: size.width, y: y)) }, with: .color(.muted), style: line)
                            }
                        }.frame(height: 128)
                        Divider()
                        Under(text: day.date.planDate?.label(days.count > 7 ? "d" : "EEEEE") ?? "", now: day.date == today)
                    }.contentShape(Rectangle()).onTapGesture { open(day.date) }
                }
            }
            Wrap(spacing: 16) {
                if let limit = limits.first { Key(text: limits.count == 1 ? "Capacity \(limit.durationLabel)" : "Capacity of each day") { Dashes().stroke(Color.muted, style: line) } }
                if days.contains(where: { $0.over > 0 }) { Key(text: "Over capacity") { Rectangle().fill(Color.signal) } }
                if narrowed, days.contains(where: { $0.load > $0.minutes }) { Key(text: "Other work") { Rectangle().fill(Color.muted.opacity(0.35)) } }
            }.padding(.top, 10)
        }.picture(ChartWords.load(days, narrowed: narrowed))
    }
}

/// The same for a long range: one bar for each week.
struct WeekBars: View {
    let weeks: [[DayProgress]]
    let narrowed: Bool
    var body: some View {
        let sums = weeks.map { $0.reduce(0) { $0 + $1.much(narrowed) } }, top = Double(max(60, sums.max() ?? 0)) * 1.04
        VStack(spacing: 0) {
            Canvas { canvas, size in
                let step = size.width / Double(sums.count)
                for (i, sum) in sums.enumerated() where sum > 0 {
                    let high = Double(sum) / top * size.height
                    canvas.fill(Path(roundedRect: CGRect(x: (Double(i) + 0.15) * step, y: size.height - high, width: step * 0.7, height: high), cornerRadius: min(3, step / 5)), with: .color(.blueInk))
                }
            }.frame(height: 128)
            Divider()
            Ends(from: weeks.first?.first?.date.shortDay ?? "", to: weeks.last?.last?.date.shortDay ?? "")
        }.picture(ChartWords.weeks(weeks, narrowed: narrowed))
    }
}
/// The first and the last date under a chart with many bars.
private struct Ends: View {
    let from, to: String
    var body: some View { HStack { Text(from); Spacer(); Text(to) }.font(.type(.labelSm)).foregroundStyle(Color.muted).padding(.top, 6) }
}

/// A calendar where a darker day has more planned time. A day past its capacity also has a red line under its number.
struct LoadMap: View {
    @Environment(Planner.self) private var model
    let days: [DayProgress]
    let today: String
    let narrowed: Bool
    let open: (String) -> Void
    private func shade(_ step: Int) -> Color { step == 0 ? .tray.opacity(0.5) : .blueInk.opacity(0.1 + Double(step) * 0.085) }
    var body: some View {
        let cal = model.calendar, first = days.first?.date.planDate ?? model.now
        let pad = (cal.component(.weekday, from: first) - cal.firstWeekday + 7) % 7
        let most = days.map { $0.much(narrowed) }.max() ?? 0
        let columns = Array(repeating: GridItem(.flexible(), spacing: 4), count: 7)
        VStack(alignment: .leading, spacing: 4) {
            LazyVGrid(columns: columns, spacing: 4) {
                ForEach(0..<7, id: \.self) { Under(text: cal.veryShortWeekdaySymbols[($0 + cal.firstWeekday - 1) % 7]) }
                ForEach(7..<(7 + pad), id: \.self) { _ in Color.clear.frame(height: 40) }
                ForEach(days) { day in
                    // Four steps, so that two days can be told apart. The number stays readable on the darkest.
                    let much = day.much(narrowed), step = much == 0 ? 0 : 1 + min(3, much * 4 / (most + 1)), now = day.date == today
                    Text(day.date.planDate?.label("d") ?? "").font(.type(now ? .labelLg : .bodySm)).foregroundStyle(Color.ink).lineLimit(1).minimumScaleFactor(0.5)
                        .frame(maxWidth: .infinity, minHeight: 40)
                        .background(shade(step), in: RoundedRectangle(cornerRadius: 6))
                        .overlay { if now { RoundedRectangle(cornerRadius: 6).strokeBorder(Color.blueInk, lineWidth: 1.5) } }
                        .overlay(alignment: .bottom) { if day.over > 0 { Capsule().fill(Color.signal).frame(width: 18, height: 2.5).padding(.bottom, 4) } }
                        .contentShape(Rectangle()).onTapGesture { open(day.date) }
                }
            }
            Wrap(spacing: 16) {
                HStack(spacing: 4) {
                    Text("Less")
                    ForEach(1..<5, id: \.self) { RoundedRectangle(cornerRadius: 3).fill(shade($0)).frame(width: 12, height: 12) }
                    Text("More")
                }.font(.type(.bodySm)).foregroundStyle(Color.muted)
                if days.contains(where: { $0.over > 0 }) { Key(text: "Over capacity") { Capsule().fill(Color.signal).frame(height: 2.5) } }
            }.padding(.top, 6)
        }.picture(ChartWords.map(days, narrowed: narrowed))
    }
}

/// Planned items as an outline with the done ones filled in, for each day or each week.
struct DonePart: Identifiable {
    let id: Int
    let name, short: String
    let now: Bool
    let planned, done: Int
    /// Up to a month by the day, and longer by the week. An item planned on two days of a week is one item of that week.
    static func parts(_ days: [DayProgress], today: String) -> [DonePart] {
        guard days.count > 31 else {
            return days.enumerated().map { i, d in
                DonePart(id: i, name: d.date.planDate?.label("EEEE d") ?? d.date, short: d.date.planDate?.label(days.count > 14 ? "d MMM" : days.count > 7 ? "d" : "EEEEE") ?? "",
                         now: d.date == today, planned: d.planned.count, done: d.done.count)
            }
        }
        return days.weeks.enumerated().map { i, week in
            let first = week[0].date
            return DonePart(id: i, name: "the week from \(first.planDate?.label("d MMMM") ?? first)", short: first.shortDay, now: false,
                            planned: Set(week.flatMap(\.planned)).count, done: Set(week.flatMap(\.done)).count)
        }
    }
}
struct DoneBars: View {
    let parts: [DonePart]
    let unit: String
    var body: some View {
        let top = Double(max(1, parts.map(\.planned).max() ?? 1))
        // A date is wider than a bar, so of many days or of weeks only the ends are named.
        let each = unit == "day" && parts.count <= 14
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .top, spacing: 0) {
                ForEach(parts) { part in
                    VStack(spacing: 0) {
                        Canvas { canvas, size in
                            let scale = (size.height - 1) / top, wide = min(22, size.width * 0.6), x = (size.width - wide) / 2
                            func bar(_ n: Int, _ inset: Double) -> Path {
                                Path(roundedRect: CGRect(x: x, y: size.height - Double(n) * scale, width: wide, height: Double(n) * scale).insetBy(dx: inset, dy: inset), cornerRadius: min(4, wide / 4))
                            }
                            if part.done > 0 { canvas.fill(bar(part.done, 0), with: .color(.moss)) }
                            if part.planned > 0 { canvas.stroke(bar(part.planned, 0.5), with: .color(.muted), lineWidth: 1) }
                        }.frame(height: 96)
                        Divider()
                        if each { Under(text: part.short, now: part.now) }
                    }
                }
            }
            if !each { Ends(from: parts.first?.short ?? "", to: parts.last?.short ?? "") }
            Wrap(spacing: 16) {
                Key(text: "Planned") { RoundedRectangle(cornerRadius: 2).strokeBorder(Color.muted, lineWidth: 1) }
                Key(text: "Done") { RoundedRectangle(cornerRadius: 2).fill(Color.moss) }
            }.padding(.top, 10)
        }.picture(ChartWords.done(parts, unit))
    }
}

extension Planner {
    private func dayKey(_ date: String) -> String { "day \(date)" }
    func readDay(_ date: String) async {
        let reader = ProgressReader(store: store)
        await book.read(dayKey(date), self) { reader.plan(date) }
    }
    /// The blocks of a day behind its numbers: with the filters, and without what only the plan of now has.
    func blocks(_ date: String, _ p: PeriodProgress, narrowed: Bool) -> [PlanEvent] {
        let plan: PlanReport? = book.last(dayKey(date), unlocked: state.unlocked), mine = Set(p.planned + p.ahead + p.added + p.finished)
        return plan?.days.first?.events.filter { $0.kind == "block" && $0.minutes > 0 && ($0.locked ? !narrowed : mine.contains($0.occurrenceId ?? $0.taskId)) } ?? []
    }
    func timed(_ date: String, _ p: PeriodProgress, narrowed: Bool) -> [PlanEvent] { blocks(date, p, narrowed: narrowed).filter { $0.segmentStart != nil } }
}
/// The day from morning to evening, as it stands now.
struct DayPicture: View {
    @Environment(Planner.self) private var model
    let date: String
    let period: PeriodProgress
    let narrowed: Bool
    var body: some View {
        let all = model.blocks(date, period, narrowed: narrowed), timed = all.filter { $0.segmentStart != nil }, loose = all.count - timed.count
        VStack(alignment: .leading, spacing: 4) {
            if !timed.isEmpty { DayTimeline(events: timed).padding(.top, 10) }
            if loose > 0 { Text("\(counted(loose, "item")) without a time").font(.type(.bodySm)).foregroundStyle(Color.muted) }
        }.task(id: "\(date) \(model.changes)") { await model.readDay(date) }
    }
}
/// The timed work of one day from left to right. What overlaps goes on a line of its own.
struct DayTimeline: View {
    @Environment(Planner.self) private var model
    @Environment(\.dynamicTypeSize) private var textSize
    let events: [PlanEvent]
    private struct Piece { let event: PlanEvent; let from, to: Double }
    private func lines(_ pieces: [Piece]) -> [[Piece]] {
        pieces.reduce(into: []) { lines, piece in
            if let at = lines.firstIndex(where: { ($0.last?.to ?? 0) <= piece.from }) { lines[at].append(piece) } else { lines.append([piece]) }
        }
    }
    var body: some View {
        let pieces = events.map { event -> Piece in
            let at = Calendar.current.dateComponents([.hour, .minute], from: event.shownStart), from = Double(at.hour ?? 0) + Double(at.minute ?? 0) / 60
            return Piece(event: event, from: from, to: min(24, from + Double(event.minutes) / 60))
        }.sorted { $0.from < $1.from }
        let rows = lines(pieces), start = min(8, floor(pieces.first?.from ?? 8)), end = max(20, ceil(pieces.map(\.to).max() ?? 20))
        let marks = textSize.isAccessibilitySize ? 1 : 2
        VStack(alignment: .leading, spacing: 0) {
            Canvas { canvas, size in
                let scale = size.width / (end - start)
                for i in 0...4 {
                    let x = Double(i) * size.width / 4
                    canvas.stroke(Path { $0.move(to: CGPoint(x: x, y: 0)); $0.addLine(to: CGPoint(x: x, y: size.height)) }, with: .color(.line), lineWidth: 1)
                }
                for (row, pieces) in rows.enumerated() {
                    for p in pieces {
                        let box = CGRect(x: (p.from - start) * scale + 1, y: Double(row) * 22 + 4, width: max(3, (p.to - p.from) * scale - 2), height: 18)
                        canvas.fill(Path(roundedRect: box, cornerRadius: 4), with: .color(p.event.done ? .moss : .wash))
                        if !p.event.done { canvas.stroke(Path(roundedRect: box.insetBy(dx: 0.75, dy: 0.75), cornerRadius: 4), with: .color(.blueInk), lineWidth: 1.5) }
                    }
                }
            }.frame(height: Double(rows.count) * 22 + 6)
            Divider()
            HStack {
                ForEach(0...marks, id: \.self) { i in
                    if i > 0 { Spacer(minLength: 0) }
                    Text(clock(start + (end - start) * Double(i) / Double(marks)))
                }
            }.font(.type(.labelSm)).foregroundStyle(Color.muted).lineLimit(1).padding(.top, 6)
            Wrap(spacing: 16) {
                if pieces.contains(where: { !$0.event.done }) { Key(text: "Planned") { RoundedRectangle(cornerRadius: 2).fill(Color.wash).overlay(RoundedRectangle(cornerRadius: 2).strokeBorder(Color.blueInk, lineWidth: 1)) } }
                if pieces.contains(where: \.event.done) { Key(text: "Done") { RoundedRectangle(cornerRadius: 2).fill(Color.moss) } }
            }.padding(.top, 10)
        }.picture(ChartWords.timeline(events, model))
    }
    private func clock(_ hour: Double) -> String {
        Calendar.current.date(bySettingHour: Int(hour) % 24, minute: 0, second: 0, of: model.now).map { Dates.clock($0, model.state.settings.timeFormat) } ?? ""
    }
}
