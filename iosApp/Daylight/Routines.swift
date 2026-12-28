import SwiftUI

// Two optional routines on Today, both off until the person turns them on: up to three priorities in the morning, and a
// look at what is left in the evening. The choice and the day's priorities stay on this phone, as ids only.

enum Routine {
    static let morning = "today.morning", evening = "today.evening", chosen = "today.priorities"
    static let limit = 3
    /// Both off and nothing chosen, as on a new phone.
    static func reset() { ([morning, evening, chosen] + Planner.oldFolds.values).forEach { UserDefaults.standard.removeObject(forKey: $0) } }
    /// The tasks chosen for `day`. Any other day has none.
    static func priorities(_ kept: String, on day: String) -> [String] {
        let parts = kept.split(separator: " ").map(String.init)
        return parts.first == day ? Array(parts.dropFirst()) : []
    }
    static func keep(_ ids: [String], on day: String) -> String { ([day] + ids).joined(separator: " ") }
}
/// A task that can be a priority today, and what is said about it.
struct Offer: Identifiable { let item: Item, note: String; var id: String { item.id } }
/// What is still open in the evening: work that can move, and the rest.
struct Leftovers { let work, rest: [PlanEvent] }

extension Planner {
    /// Whether Today has a line or a list of a routine now.
    var showsRoutines: Bool {
        let kept = Routine.priorities(UserDefaults.standard.string(forKey: Routine.chosen) ?? "", on: Dates.day(now))
        return prefs.today.morning && (!isEvening || kept.contains { state.item($0) != nil }) || prefs.today.evening && isEvening
    }
    /// Evening starts when working hours end, or at 6 PM.
    var isEvening: Bool { now.label("HH:mm") >= state.settings.workHours?.end ?? "18:00" }
    func plannedNote(_ event: PlanEvent) -> String {
        if event.kind == "deadline" { return "Due " + shortDay(event.start) }
        return event.block?.time == nil ? "Any time today" : Dates.clock(event.start.localDate, state.settings.timeFormat)
    }
    /// What can be a priority: what is open today, what is overdue, and what has no time yet. The ones chosen before come along.
    func offers(_ report: PlanReport, before: [String]) -> [Offer] {
        var seen = Set<String>()
        let events = ((report.days.first?.events ?? []).filter { !$0.done } + report.overdue).filter { !$0.locked && seen.insert($0.taskId).inserted }
        let offered = events.compactMap { event in state.item(event.taskId).map { Offer(item: $0, note: plannedNote(event)) } }
            + report.unscheduled.filter { !seen.contains($0) }.compactMap { state.item($0) }.map { Offer(item: $0, note: "") }
        return before.filter { id in !offered.contains { $0.id == id } }.compactMap { state.item($0) }.map { Offer(item: $0, note: "") } + offered
    }
    func leftovers(_ day: PlanDay?) -> Leftovers {
        let open = (day?.events ?? []).filter { !$0.done && !$0.locked && state.item($0.taskId) != nil }
        func key(_ event: PlanEvent) -> String { event.taskId + "/" + (event.occurrenceId ?? "") }
        let work = open.filter { $0.kind == "block" && $0.block != nil }
        var seen = Set(work.map(key))
        return Leftovers(work: work, rest: open.filter { $0.kind != "block" && seen.insert(key($0)).inserted })
    }
    /// "tomorrow", or "Fri 18 Dec"
    func dayName(_ date: Date) -> String { Dates.day(date) == Dates.day(now.daysLater(1)) ? "tomorrow" : date.label("EEE d MMM") }
    /// Moves today's chosen work to another day at its own time, with one Undo. No deadline changes.
    func moveWork(_ events: [PlanEvent], to date: Date) -> Bool {
        let moves = events.compactMap { event in
            previewMove(moveOf(event, to: Calendar.current.startOfDay(for: date).at(minute: event.start.localDate.minuteOfDay))).map { fields(event, $0, scope: event.ownScope) }
        }
        guard moves.count == events.count else { error = "Some of this work can’t be moved. Open its task to change it."; return false }
        let text = "\(moves.count) moved to \(dayName(date))"
        guard sendAll("editBlock", moves, text) else { return false }
        if let over = report(date, date).days.first?.overBy, over > 0, var said = message {
            said = Message(text: text + " · That day is over by " + over.durationLabel, change: said.change, also: said.also)
            show(said)
        }
        return true
    }
}

/// The morning and evening parts of Today, for whoever turned them on.
struct Routines: View {
    @Environment(Planner.self) var model
    let day: PlanDay?
    @AppStorage(Routine.chosen) private var kept = ""
    var body: some View {
        let tasks = Routine.priorities(kept, on: Dates.day(model.now)).compactMap { model.state.item($0) }
        let morning = model.prefs.today.morning, evening = model.prefs.today.evening
        if morning && !tasks.isEmpty { priorities(tasks) }
        else if morning && !model.isEvening { line("Choose today’s priorities", "sunrise") { model.modal = .priorities } }
        if evening && model.isEvening { line("See what is left today", "moon.stars") { model.modal = .evening } }
    }
    private func priorities(_ tasks: [Item]) -> some View {
        VStack(spacing: 0) {
            HStack {
                Text("Priorities").sectionLabel()
                Spacer()
                Button { model.modal = .priorities } label: {
                    Text("Change").font(.type(.labelLg)).foregroundStyle(Color.blueInk).frame(minWidth: 44, minHeight: 44, alignment: .trailing).contentShape(Rectangle())
                }.accessibilityLabel("Change priorities")
            }.padding(.horizontal, 14)
            ForEach(tasks) { task in
                // A repeating task is done for today when today's date of it is.
                let event = day?.events.first { $0.taskId == task.id && $0.occurrenceId != nil }, done = event?.done ?? task.done
                Divider()
                HStack(spacing: 0) {
                    Button { model.toggle([task.id], complete: !done, occurrence: event?.occurrenceId ?? task.nextOccurrenceId) } label: {
                        Image(systemName: done ? "checkmark.circle.fill" : "circle").iconFont(20, weight: .light)
                            .foregroundStyle(done ? Color.moss : Color.muted).frame(width: 44, height: 48).contentShape(Rectangle())
                    }.accessibilityLabel((done ? "Reopen " : "Complete ") + task.title)
                    Button { model.path.append(.item(task.id)) } label: {
                        Text(task.title).strikethrough(done).foregroundStyle(done ? Color.muted : Color.ink).multilineTextAlignment(.leading)
                            .padding(.vertical, 10).padding(.trailing, 14).frame(maxWidth: .infinity, minHeight: 48, alignment: .leading).contentShape(Rectangle())
                    }
                }.buttonStyle(.borderless)
            }
        }.surface().accessibilityElement(children: .contain).accessibilityIdentifier("Priorities")
    }
    private func line(_ title: String, _ icon: String, _ open: @escaping () -> Void) -> some View {
        Button(action: open) {
            HStack(spacing: 10) {
                Image(systemName: icon).iconFont(17).foregroundStyle(Color.muted).frame(width: 24).accessibilityHidden(true)
                Text(title).foregroundStyle(Color.ink).multilineTextAlignment(.leading)
                Spacer(minLength: 0)
                Image(systemName: "chevron.right").iconFont(12, weight: .semibold).foregroundStyle(Color.muted).accessibilityHidden(true)
            }.padding(.horizontal, 14).padding(.vertical, 8).frame(minHeight: 48).surface().contentShape(Rectangle())
        }
    }
}

/// A sheet of Today: what it is about, its rows, and one button that stays in view unless large text needs the room.
private struct RoutineSheet<Content: View>: View {
    @Environment(\.dismiss) var dismiss
    @Environment(\.dynamicTypeSize) private var textSize
    let title, button: String
    let enabled: Bool
    let act: () -> Void
    @ViewBuilder let content: () -> Content
    var body: some View {
        let large = textSize.isAccessibilitySize
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    content()
                    if large { action }
                }.frame(maxWidth: .infinity, alignment: .leading).padding(20)
            }.background(Color.paper)
                .safeAreaInset(edge: .bottom, spacing: 0) {
                    if !large { action.padding(.horizontal, 20).padding(.vertical, 12).background(Color.paper).overlay(alignment: .top) { Divider() } }
                }
                .navigationTitle(title).navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
    }
    private var action: some View { Button(action: act) { Text(button).fullButton() }.disabled(!enabled).opacity(enabled ? 1 : 0.5) }
}
private struct CheckRow: View {
    let title, note: String
    let on: Bool
    var enabled = true
    let change: () -> Void
    var body: some View {
        Button(action: change) {
            HStack(spacing: 4) {
                Image(systemName: on ? "checkmark.circle.fill" : "circle").iconFont(22, weight: .light)
                    .foregroundStyle(on ? Color.blueInk : Color.muted).frame(width: 44, height: 44)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).foregroundStyle(enabled ? Color.ink : Color.muted)
                    if !note.isEmpty { LengthText(note).font(.type(.bodySm)).foregroundStyle(Color.muted) }
                }.multilineTextAlignment(.leading)
            }.padding(.vertical, 6).padding(.trailing, 14).frame(maxWidth: .infinity, minHeight: 52, alignment: .leading).contentShape(Rectangle())
        }.buttonStyle(.plain).disabled(!enabled).accessibilityElement(children: .combine).accessibilityAddTraits(on ? .isSelected : [])
    }
}

struct PrioritySheet: View {
    @Environment(Planner.self) var model
    @Environment(\.dismiss) var dismiss
    @AppStorage(Routine.chosen) private var kept = ""
    @State private var picked: [String]?
    var body: some View {
        let today = Dates.day(model.now)
        let before = Routine.priorities(kept, on: today).filter { model.state.item($0) != nil }
        let offers = model.offers(model.report(model.now, model.now), before: before)
        let chosen = (picked ?? before).filter { id in offers.contains { $0.id == id } }
        let button = offers.isEmpty ? "Done" : chosen.isEmpty ? (before.isEmpty ? "Nothing selected" : "Clear priorities")
            : chosen.count == 1 ? "Save 1 priority" : "Save \(chosen.count) priorities"
        RoutineSheet(title: "Today’s priorities", button: button, enabled: offers.isEmpty || chosen != before) {
            if !offers.isEmpty { kept = Routine.keep(chosen, on: today) }
            dismiss()
        } content: {
            Text("Choose up to three. The rest of the day stays as planned.").font(.type(.bodyMd)).foregroundStyle(Color.muted)
            if offers.isEmpty { Text("Nothing is open today.") }
            else {
                VStack(spacing: 0) {
                    ForEach(offers) { offer in
                        let on = chosen.contains(offer.id)
                        if offer.id != offers.first?.id { Divider().padding(.leading, 48) }
                        CheckRow(title: offer.item.title, note: offer.note, on: on, enabled: on || chosen.count < Routine.limit) {
                            picked = on ? chosen.filter { $0 != offer.id } : chosen + [offer.id]
                        }
                    }
                }.surface()
            }
        }
    }
}
/// What is still open today. Only ticked work moves, all of it with one Undo, and no deadline changes.
struct EveningSheet: View {
    @Environment(Planner.self) var model
    @Environment(\.dismiss) var dismiss
    @State private var ticked = Set<String>()
    @State private var target: Date?
    var body: some View {
        let left = model.leftovers(model.report(model.now, model.now).days.first)
        let tomorrow = Calendar.current.startOfDay(for: model.now).daysLater(1), date = max(tomorrow, target ?? tomorrow)
        let chosen = left.work.filter { ticked.contains($0.id) }
        RoutineSheet(title: "What is left today", button: left.work.isEmpty ? "Done" : chosen.isEmpty ? "Nothing selected" : "Move \(chosen.count) to \(model.dayName(date))",
                     enabled: left.work.isEmpty || !chosen.isEmpty) {
            if left.work.isEmpty || model.moveWork(chosen, to: date) { dismiss() }
        } content: {
            if left.work.isEmpty && left.rest.isEmpty { Text("Everything planned for today is done.") }
            if !left.work.isEmpty {
                VStack(alignment: .leading, spacing: 10) {
                    Text("Still open · \(left.work.count)").sectionLabel()
                    VStack(spacing: 0) {
                        ForEach(left.work) { event in
                            if event.id != left.work.first?.id { Divider().padding(.leading, 48) }
                            CheckRow(title: model.state.item(event.taskId)?.title ?? "", note: model.plannedNote(event) + (event.minutes > 0 ? " · " + event.minutes.durationLabel : ""),
                                     on: ticked.contains(event.id)) { ticked.formSymmetricDifference([event.id]) }
                        }
                    }.surface()
                    Text("Choose what to move. It keeps its time of day, and deadlines do not change.").font(.type(.bodySm)).foregroundStyle(Color.muted)
                }
                DatePicker("Move to", selection: Binding(get: { date }, set: { target = $0 }), in: tomorrow..., displayedComponents: .date)
                    .padding(.horizontal, 14).padding(.vertical, 6).surface()
            }
            if !left.rest.isEmpty {
                VStack(alignment: .leading, spacing: 10) {
                    Text("Also open today · \(left.rest.count)").sectionLabel()
                    VStack(spacing: 0) {
                        ForEach(left.rest) { event in
                            if event.id != left.rest.first?.id { Divider() }
                            Button { model.modal = nil; model.path.append(.item(event.taskId)) } label: {
                                HStack {
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(model.state.item(event.taskId)?.title ?? "").foregroundStyle(Color.ink)
                                        Text(model.plannedNote(event)).font(.type(.bodySm)).foregroundStyle(Color.muted)
                                    }.multilineTextAlignment(.leading)
                                    Spacer(minLength: 8)
                                    Image(systemName: "chevron.right").iconFont(12, weight: .semibold).foregroundStyle(Color.muted).accessibilityHidden(true)
                                }.padding(.horizontal, 14).padding(.vertical, 8).frame(minHeight: 52).contentShape(Rectangle())
                            }.buttonStyle(.plain)
                        }
                    }.surface()
                }
            }
        }
    }
}
