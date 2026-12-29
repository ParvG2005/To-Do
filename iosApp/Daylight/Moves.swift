import SwiftUI

// Moving planned work: by dragging it, and by the sheet that does the same with buttons. Neither changes a deadline.

/// Where one block should go. The shared core snaps it to quarter hours and says what would happen.
struct MoveRequest: Encodable, Equatable {
    let taskId: String
    let start: Due
    var durationMin: Int?
    var blockId, occurrenceId: String?
}
/// What a move would do. Nothing is saved yet.
struct MovePreview: Decodable, Equatable {
    struct Overlap: Decodable, Equatable { let title: String; let locked: Bool }
    /// Planned minutes of a day the move touches. `capacity` is nil when that weekday has none.
    struct Load: Decodable, Equatable {
        let date: String
        let before, after: Int
        var capacity: Int?
        let closed: Bool
        let over: Int
        /// "1h 15m planned of 4h"
        var text: String { Self.text(after, capacity, closed: closed) }
        /// How full a day is. Without a capacity there is nothing to compare with, so it never says that time is free.
        static func text(_ minutes: Int, _ capacity: Int?, closed: Bool) -> String {
            if closed { return "Day off · \(minutes.durationLabel) planned" }
            return minutes.durationLabel + " planned" + (capacity.map { " of " + $0.durationLabel } ?? " · Capacity not set")
        }
        /// What a choice does to the day: "Wednesday becomes 2h of 3h".
        var becomes: String {
            let day = date.planDate?.label("EEEE") ?? date
            guard let capacity else { return "\(day) becomes \(after.durationLabel). Capacity not set" }
            return over > 0 ? "\(day) is still over by \(over.durationLabel)" : "\(day) becomes \(after.durationLabel) of \(capacity.durationLabel)"
        }
    }
    let block: WorkBlock
    let overlaps: [Overlap]
    let days: [Load]
    let endsLate: Bool
    /// "Overlaps Call with Priya and 1 more". Locked Private work has no name.
    var overlapText: String? {
        guard let first = overlaps.first else { return nil }
        return "Overlaps " + (first.locked ? "private work" : first.title) + (overlaps.count > 1 ? " and \(overlaps.count - 1) more" : "")
    }
}
/// A repeating block that was dropped, until the person says which dates move with it.
struct PendingMove { let event: PlanEvent; let move: MovePreview }
/// One step of a move as an action, for people who can't drag.
struct MoveAction { let name: String; let run: @MainActor () -> Void }

extension PlanEvent {
    /// Whether it can be dragged: timed work that is open and not locked.
    var movable: Bool { kind == "block" && block?.time != nil && !done && !locked }
    /// Which dates a change reaches when nobody is asked.
    var ownScope: String { occurrenceId == nil ? "all" : "one" }
    /// The same work somewhere else, to draw it while it is dragged.
    func shifted(by minutes: Int, length: Int) -> PlanEvent {
        guard var work = block else { return self }
        let at = start.localDate.addingTimeInterval(Double(minutes) * 60)
        let due = Dates.due(at, timed: true)
        work.date = due.date; work.time = due.time; work.zone = due.zone; work.durationMin = length
        work.epochMillis = Int64(at.timeIntervalSince1970 * 1000)
        return PlanEvent(taskId: taskId, kind: kind, occurrenceId: occurrenceId, block: work, start: work.start, minutes: length, missed: missed,
                         overlap: false, done: done, blockedBy: blockedBy, status: status)
    }
}
extension WorkBlock {
    /// When it starts on this device, in whatever zone it was planned.
    var localStart: Due {
        guard time != nil else { return Due(date: date) }
        if epochMillis != nil { return Dates.due(start.localDate, timed: true) }
        let reader = Dates.format("yyyy-MM-dd HH:mm")
        reader.timeZone = zone.flatMap(TimeZone.init(identifier:)) ?? .current
        return Dates.due(reader.date(from: date + " " + (time ?? "")) ?? start.localDate, timed: true)
    }
}
extension Date {
    /// `minute` minutes into this day by the clock on the wall. Past either end it is another day.
    func at(minute: Int) -> Date {
        let days = Int((Double(minute) / 1440).rounded(.down)), rest = minute - days * 1440
        let day = Calendar.current.startOfDay(for: self).daysLater(days)
        return Calendar.current.date(bySettingHour: rest / 60, minute: rest % 60, second: 0, of: day) ?? day
    }
    var minuteOfDay: Int {
        let clock = Calendar.current.dateComponents([.hour, .minute], from: self)
        return (clock.hour ?? 0) * 60 + (clock.minute ?? 0)
    }
}
extension Int {
    /// The next quarter hour after these minutes, or before them.
    func quarter(_ direction: Int) -> Int { direction > 0 ? (self / 15 + 1) * 15 : (self + 14) / 15 * 15 - 15 }
    var overText: String { "Over by " + durationLabel }
}

extension Planner {
    static let moveTitle = "Move or change length"
    static let cannotMove = "This work can’t be moved. Open the task to change it."

    /// The block of `event` at another start on this device's clock, or another length. It keeps its own time zone.
    func moveOf(_ event: PlanEvent, to start: Date? = nil, minutes: Int? = nil) -> MoveRequest {
        let block = event.block ?? WorkBlock(date: event.start.date, time: event.start.time)
        var place = Due(date: block.date, time: block.time, zone: block.zone)
        if let start, block.time == nil { place = Due(date: Dates.day(start)) }
        else if let start {
            let zone = block.zone.flatMap(TimeZone.init(identifier:)) ?? .current
            func text(_ pattern: String) -> String { let f = Dates.format(pattern); f.timeZone = zone; return f.string(from: start) }
            place = Due(date: text("yyyy-MM-dd"), time: text("HH:mm"), zone: zone.identifier)
        }
        return MoveRequest(taskId: event.taskId, start: place, durationMin: minutes, blockId: block.id, occurrenceId: event.occurrenceId)
    }
    /// What would happen if this move were made, or nil when it can't be.
    func previewMove(_ request: MoveRequest) -> MovePreview? {
        guard let data = try? JSONEncoder().encode(request) else { return nil }
        struct Reply: Decodable { let ok: Bool }
        let reply = Data(store.previewMove(request: String(decoding: data, as: UTF8.self)).utf8)
        guard (try? JSONDecoder().decode(Reply.self, from: reply))?.ok == true else { return nil }
        return try? JSONDecoder().decode(MovePreview.self, from: reply)
    }
    /// Where a drag ended: `day` days on, `at` that start, or `minutes` long. A repeating block comes back, to ask which dates move.
    func drop(_ event: PlanEvent, at start: Date? = nil, minutes: Int? = nil) -> PendingMove? {
        guard !event.locked, event.block != nil else { return nil }
        guard let move = previewMove(moveOf(event, to: start, minutes: minutes)) else { error = Self.cannotMove; return nil }
        guard event.occurrenceId == nil else { return PendingMove(event: event, move: move) }
        saveMove(event, move, scope: "all")
        return nil
    }
    /// The same time of day, `days` later.
    func start(_ event: PlanEvent, days: Int) -> Date {
        let at = event.start.localDate
        return Calendar.current.startOfDay(for: at).daysLater(days).at(minute: at.minuteOfDay)
    }
    /// The commands that save a previewed move.
    func fields(_ event: PlanEvent, _ move: MovePreview, scope: String) -> [String: Any] {
        var block = move.block
        block.epochMillis = nil
        var fields: [String: Any] = ["id": event.taskId, "block": block.payload, "scope": scope]
        fields["occurrenceId"] = event.occurrenceId
        return fields
    }
    /// Saves a move that was previewed, as one change with its own Undo.
    @discardableResult func saveMove(_ event: PlanEvent, _ move: MovePreview, scope: String) -> Bool {
        let text = movedText(event, move)
        guard send("editBlock", fields(event, move, scope: scope), toast: text) else { return false }
        if state.item(event.taskId)?.warning == true {
            show(Message(text: text + " · Scheduled before a prerequisite finishes", change: message?.change))
        }
        return true
    }
    private func movedText(_ event: PlanEvent, _ move: MovePreview) -> String {
        let from = event.block, to = move.block.localStart
        let over = move.days.first { $0.date == to.date }?.over ?? 0
        let late = move.endsLate ? deadline(of: event).map(endsLateText) : nil
        return [from?.date == move.block.date && from?.time == move.block.time ? "Now " + move.block.durationMin.durationLabel : "Moved to " + inline(to),
                move.overlapText, over > 0 ? over.overText : nil, late].compactMap(\.self).joined(separator: " · ")
    }

    /// The deadline of the task, or of this one date of a repeating task.
    func deadline(of event: PlanEvent) -> Due? {
        guard let task = state.item(event.taskId) else { return nil }
        return event.occurrenceId == nil || event.occurrenceId == task.nextOccurrenceId ? task.deadline
            : deadline(event.taskId, occurrence: event.occurrenceId)?.deadline
    }
    /// "Fri 5 PM", "today 5 PM". The date is added once the weekday alone would not say which week.
    func shortDay(_ due: Due) -> String {
        let day = due.localDate, cal = Calendar.current
        let ahead = cal.dateComponents([.day], from: cal.startOfDay(for: now), to: cal.startOfDay(for: day)).day ?? 0
        let clock = due.time == nil ? "" : " " + Dates.clock(day, state.settings.timeFormat)
        if ahead == -1 { return "yesterday" + clock }
        return (2...6).contains(ahead) ? day.label("EEE") + clock : inline(due)
    }
    /// When open work on a task is planned, for its row: "Sat 5 PM". A repeating one says its next date, unless its deadline does.
    func plannedText(_ item: Item) -> String? {
        guard !item.done else { return nil }
        var at = item.work(at: now)?.localStart
        if item.repeatRule != nil {
            guard let next = item.nextOccurrenceId?.split(separator: "@").last.map(String.init) else { return nil }
            at = Due(date: String(next.prefix(10)), time: next.contains("T") ? String(next.suffix(5)) : at?.time)
            if let due = item.deadline, due.date == at?.date, due.time == at?.time || at?.time == nil { return nil }
        }
        return at.map(shortDay).map { $0.prefix(1).uppercased() + $0.dropFirst() }
    }
    func endsLateText(_ due: Due) -> String { "Ends after the deadline, " + shortDay(due) }
    /// "Due Fri 5 PM", or "Due soon, tomorrow 9 AM".
    func dueText(_ due: Due, soon: Bool) -> String { (soon ? "Due soon, " : "Due ") + shortDay(due) }

    /// `event` as it is saved now. A second quick action can come before the page shows the first.
    private func latest(_ event: PlanEvent) -> PlanEvent? {
        let saved = event.occurrenceId.map { blocks(event.taskId, occurrence: $0) } ?? tasksById[event.taskId]?.blocks ?? []
        guard var block = saved.first(where: { $0.id == event.block?.id }) else { return nil }
        block.zone = block.zone ?? event.block?.zone
        var now = event
        now.block = block
        now.start = block.start
        return now
    }
    /// Every drag as an action for VoiceOver. A repeating block changes on this date only.
    func moveActions(_ event: PlanEvent) -> [MoveAction] {
        guard let block = event.block, !event.done, !event.locked else { return [] }
        func action(_ name: String, to start: @escaping (PlanEvent) -> Date? = { _ in nil }, minutes: @escaping (Int) -> Int? = { _ in nil }) -> MoveAction {
            MoveAction(name: name) { [weak self] in
                guard let self else { return }
                guard let now = latest(event), let length = now.block?.durationMin,
                      let move = previewMove(moveOf(now, to: start(now), minutes: minutes(length))) else { error = Self.cannotMove; return }
                saveMove(now, move, scope: event.ownScope)
            }
        }
        func step(_ direction: Int) -> (PlanEvent) -> Date? {
            return { let at = $0.start.localDate; return at.at(minute: at.minuteOfDay.quarter(direction)) }
        }
        var actions = [MoveAction]()
        if event.movable {
            actions = [action("Move 15 minutes earlier", to: step(-1)),
                       action("Move 15 minutes later", to: step(1)),
                       action("Make 15 minutes longer", minutes: { $0.quarter(1) })]
            if block.durationMin > 15 { actions.append(action("Make 15 minutes shorter", minutes: { max(15, $0.quarter(-1)) })) }
        }
        return actions + [action("Move to the previous day", to: { self.start($0, days: -1) }), action("Move to the next day", to: { self.start($0, days: 1) })]
    }
}

/// One short statement with its symbol, which stays on the first line when the words wrap.
struct Fact: View {
    let icon: String, text: String
    var tint = Color.muted
    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 5) {
            Image(systemName: icon).imageScale(.small).accessibilityHidden(true)
            LengthText(text).fixedSize(horizontal: false, vertical: true)
        }.font(.type(.bodySm)).foregroundStyle(tint).multilineTextAlignment(.leading)
    }
}
/// The load of each day a move touches, and what would be wrong with it.
struct MoveFacts: View {
    @Environment(Planner.self) var model
    let move: MovePreview
    let deadline: Due?
    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            ForEach(move.days, id: \.date) { day in
                LengthText((day.date.planDate?.label("EEE d MMM") ?? day.date) + " · " + day.text).font(.type(.bodyMd)).fixedSize(horizontal: false, vertical: true)
                if day.over > 0 { Fact(icon: "exclamationmark.circle", text: day.over.overText, tint: .signal) }
            }
            if let text = move.overlapText { Fact(icon: "square.on.square", text: text, tint: .ink) }
            if move.endsLate, let deadline { Fact(icon: "flag", text: model.endsLateText(deadline), tint: .ink) }
        }.foregroundStyle(Color.ink).frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// What the move sheet holds: a day, a start and a length, each a step at a time.
struct MoveDraft: Equatable {
    var start: Date
    var minutes: Int
    init(_ event: PlanEvent) { start = event.start.localDate; minutes = event.block?.durationMin ?? 0 }
    mutating func day(_ n: Int) { start = Calendar.current.startOfDay(for: start).daysLater(n).at(minute: start.minuteOfDay) }
    /// To the next quarter hour, on the day before or after once midnight is passed.
    mutating func time(_ direction: Int) { start = start.at(minute: start.minuteOfDay.quarter(direction)) }
    mutating func length(_ direction: Int) { minutes = max(15, minutes.quarter(direction)) }
}
/// Every drag as buttons: day, start and length, with the same preview. Opened from the menu of the work.
struct MoveSheet: View {
    @Environment(Planner.self) var model
    @Environment(\.dynamicTypeSize) private var textSize
    let event: PlanEvent
    @State private var draft: MoveDraft
    @State private var scope = "one"
    init(event: PlanEvent) { self.event = event; _draft = State(initialValue: MoveDraft(event)) }
    private var first: MoveDraft { MoveDraft(event) }
    private var request: MoveRequest { model.moveOf(event, to: draft.start == first.start ? nil : draft.start, minutes: draft.minutes) }
    var body: some View {
        let timed = event.block?.time != nil
        let deadline = model.deadline(of: event)
        let move = model.previewMove(request)
        EditorForm(title: textSize.isAccessibilitySize ? "Move work" : Planner.moveTitle, enabled: draft != first, save: save, changed: draft != first, isPrivate: !model.state.isPublic([event.taskId])) {
            Section { Text(model.state.item(event.taskId)?.title ?? "").font(.type(.titleMd)) }
            Section {
                step("Day", draft.start.label("EEE d MMM"), { draft.day(1) }, { draft.day(-1) })
                if timed {
                    step("Starts", Dates.clock(draft.start, model.state.settings.timeFormat), { draft.time(1) }, { draft.time(-1) })
                    step("Length", draft.minutes.durationLabel, { draft.length(1) }, draft.minutes > 15 ? { draft.length(-1) } : nil)
                }
                Button(timed ? "Set an exact time" : "Set a time") {
                    if let block = event.block { model.modal = .block(event.taskId, block, event.occurrenceId) }
                }.foregroundStyle(Color.blueInk)
            }
            Section {
                if let move { MoveFacts(move: move, deadline: deadline) }
                if let deadline, move?.endsLate == false {
                    Text("The deadline stays \(model.shortDay(deadline)).").font(.type(.bodySm)).foregroundStyle(Color.muted)
                }
            }.listRowSeparator(.hidden)
            if event.occurrenceId != nil {
                Section("Change") {
                    Picker("Change", selection: $scope) {
                        Text("This one").tag("one"); Text("This and future").tag("future"); Text("All").tag("all")
                    }.pickerStyle(.inline).labelsHidden()
                }
            }
        }
    }
    private func step(_ name: String, _ value: String, _ more: @escaping () -> Void, _ less: (() -> Void)?) -> some View {
        StepRow(name: name, value: value, more: more, less: less) {
            ViewThatFits(in: .horizontal) {
                HStack { Text(name); Spacer(minLength: 8); LengthText(value).font(.type(.titleMd)).monospacedDigit() }
                VStack(alignment: .leading, spacing: 2) { Text(name); LengthText(value).font(.type(.titleMd)).monospacedDigit() }
            }
        }
    }
    private func save() -> Bool {
        guard let move = model.previewMove(request) else { model.error = Planner.cannotMove; return false }
        return model.saveMove(event, move, scope: event.occurrenceId == nil ? "all" : scope)
    }
}

/// A stepper beside its own words. VoiceOver hears the name once and the value as a value.
struct StepRow<Words: View>: View {
    let name, value: String
    let more, less: (() -> Void)?
    @ViewBuilder let words: () -> Words
    var body: some View {
        HStack {
            words().frame(maxWidth: .infinity, alignment: .leading).accessibilityHidden(true)
            Stepper(name, onIncrement: more, onDecrement: less).labelsHidden().accessibilityValue(value.inWords)
        }
    }
}

extension View {
    /// Asked after a repeating block was dropped somewhere else.
    func asksWhichDates(_ pending: Binding<PendingMove?>, _ model: Planner) -> some View {
        confirmationDialog("Move recurring block", isPresented: Binding(get: { pending.wrappedValue != nil }, set: { if !$0 { pending.wrappedValue = nil } }),
                           titleVisibility: .visible, presenting: pending.wrappedValue) { drop in
            ForEach([("one", "This occurrence"), ("future", "This and future occurrences"), ("all", "All occurrences")], id: \.0) { scope, name in
                Button(name) { model.saveMove(drop.event, drop.move, scope: scope) }
            }
            Button("Cancel", role: .cancel) {}
        }.onChange(of: model.state.unlocked) { pending.wrappedValue = nil }
    }
}
