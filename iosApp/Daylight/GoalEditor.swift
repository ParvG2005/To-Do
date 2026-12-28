import SwiftUI

// The goal builder. The goal always stands in one plain sentence above "Save goal", and nothing is saved before it.

private struct GoalKind: Identifiable {
    let id, title, note: String
    let start: GoalDraft
    static let all = [
        GoalKind(id: "finish", title: "Finish tasks", note: "How many you complete", start: GoalDraft(metric: "finish", target: 5, period: "week")),
        GoalKind(id: "deadlines", title: "Meet deadlines", note: "The share done by its deadline", start: GoalDraft(metric: "deadlines", target: 90, period: "week")),
        GoalKind(id: "tracker", title: "Use a tracker", note: "What you log there", start: GoalDraft(metric: "tracker")),
        GoalKind(id: "planned", title: "Plan time", note: "The hours you set aside", start: GoalDraft(metric: "planned", target: 300, period: "week")),
        GoalKind(id: "overload", title: "Avoid full days", note: "Days with more planned than their capacity", start: GoalDraft(metric: "overload", target: 1, period: "week", atMost: true))
    ]
}

struct GoalEditor: View {
    @Environment(Planner.self) private var model
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var textSize
    @Environment(\.verticalSizeClass) private var height
    let id: String?
    @State private var goal = GoalKind.all[0].start
    /// The goal as it was opened, once it is read.
    @State private var first: GoalDraft?

    private var ready: Bool { goal.metric != "tracker" || goal.trackerId != nil }
    private var isPrivate: Bool {
        !model.state.isPublicList(goal.listId) || goal.trackerId.map { model.state.tracking.item($0)?.isPrivate != false } == true
    }
    var body: some View {
        let goals = model.goals, old = goals?.first { $0.id == id }
        // The sentence stays in sight while there is room for it.
        let pinned = !textSize.isAccessibilitySize && height != .compact
        NavigationStack {
            Form {
                if goals != nil, id != nil, old == nil { Text("This goal isn’t available.").foregroundStyle(Color.muted) }
                else if first != nil {
                    fields(old, goals ?? [])
                    if !pinned { Section { summary.padding(.vertical, 8) } }
                }
            }
            .scrollContentBackground(.hidden).background(Color.paper).scrollDismissesKeyboard(.interactively)
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if pinned, first != nil {
                    VStack(spacing: 0) { Divider(); summary.padding(.horizontal, 20).padding(.vertical, 12) }.background(Color.paper.ignoresSafeArea(edges: .bottom))
                }
            }
            .navigationTitle(id == nil ? "New goal" : "Edit goal").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }.font(.bodyText()).foregroundStyle(Color.ink)
            .draft(first != nil && goal != first, isPrivate: isPrivate)
            .task(id: model.changes) {
                await model.readGoals()
                guard first == nil else { return }
                if id == nil { first = goal } else if let saved = model.goals?.first(where: { $0.id == id }) { goal = saved.draft; first = goal }
            }
    }

    private var summary: some View {
        VStack(alignment: .leading, spacing: 10) {
            if ready { LengthText(model.sentence(goal)).font(.type(.titleLg)).fixedSize(horizontal: false, vertical: true) }
            if id != nil { Text("A new target counts from today. Earlier results keep theirs.").font(.type(.bodySm)).foregroundStyle(Color.muted) }
            Button { if model.saveGoal(goal) { dismiss() } } label: { Text("Save goal").fullButton().opacity(ready ? 1 : 0.4) }.buttonStyle(.borderless).disabled(!ready)
        }.frame(maxWidth: .infinity, alignment: .leading)
    }

    @ViewBuilder private func fields(_ old: Goal?, _ goals: [Goal]) -> some View {
        if let old {
            Text("\(GoalKind.all.first { $0.id == old.metric }?.title ?? "Goal"). To follow something else, add a new goal.").foregroundStyle(Color.muted).listRowBackground(Color.clear)
        } else {
            Section {
                ForEach(GoalKind.all) { kind in
                    ChoiceRow(title: kind.title, note: kind.note, on: goal.metric == kind.id) { if goal.metric != kind.id { goal = kind.start } }
                }
            } header: { heading("What to follow") }
        }
        if goal.metric == "tracker" { tracker(old, goals) }
        else {
            target
            if goal.metric != "overload" {
                Section { ScopeFields(list: $goal.listId, tag: $goal.tag, priority: $goal.priority) } header: { heading("Which tasks") }
            }
            // One day can't hold several overloaded days.
            often(goal.metric == "overload" ? ["week", "month", "custom"] : ["day", "week", "month", "custom"])
        }
    }
    private func heading(_ text: String) -> some View { Text(text).sectionLabel().textCase(nil) }

    private var direction: some View {
        Picker("Comparison", selection: $goal.atMost) { Text("At least").tag(false); Text("At most").tag(true) }.pickerStyle(.segmented)
    }
    private var target: some View {
        func whole(_ part: @escaping (Int) -> Int = { $0 }, _ joined: @escaping (Int, Int) -> Int = { new, _ in new }) -> Binding<Int> {
            Binding { part(Int(goal.target ?? 0)) } set: { goal.target = Double(joined($0, Int(goal.target ?? 0))) }
        }
        return Section {
            switch goal.metric {
            case "finish":
                direction
                CountField(label: "Tasks", value: whole(), range: (goal.atMost ? 0 : 1)...999)
            case "deadlines": CountField(label: "Percent met", value: whole(), range: 1...100, step: 5)
            case "planned":
                direction
                CountField(label: "Hours", value: whole({ $0 / 60 }) { $0 * 60 + $1 % 60 }, range: 0...744)
                CountField(label: "Minutes", value: whole({ $0 % 60 }) { $1 / 60 * 60 + $0 }, range: 0...59, step: 15)
            default: CountField(label: "Overloaded days at most", value: whole(), range: 0...999)
            }
        } header: { heading("Target") } footer: {
            if goal.metric == "deadlines" { Text("Out of the deadlines that were met or have passed.") }
            if goal.metric == "overload" { Text("A day is overloaded when more is planned than its capacity. All your work counts.") }
        }.id(goal.metric)
    }

    private func often(_ periods: [String]) -> some View {
        Section {
            let choice = Picker("How often", selection: Binding { goal.period ?? "week" } set: { period in
                goal.period = period
                goal.start = period == "custom" ? goal.start ?? Dates.day(model.now) : nil
                goal.end = period == "custom" ? goal.end ?? Dates.day(model.now.daysLater(29)) : nil
            }) {
                ForEach(periods, id: \.self) { Text(["day": "Each day", "week": "Each week", "month": "Each month"][$0] ?? "Your dates").tag($0) }
            }
            if textSize.isAccessibilitySize { choice.pickerStyle(.menu) } else { choice.pickerStyle(.segmented) }
            if goal.period == "custom" { DayRange(start: $goal.start, end: $goal.end) }
        } header: { heading("How often") }
    }

    @ViewBuilder private func tracker(_ old: Goal?, _ goals: [Goal]) -> some View {
        let trackers = model.state.tracking.trackers.filter { !$0.archived && $0.deletedAt == nil }
        if old == nil {
            Section {
                if trackers.isEmpty {
                    Text("You have no trackers yet.").foregroundStyle(Color.muted)
                    Button("Start a tracker") { model.modal = .trackStart }.foregroundStyle(Color.blueInk)
                }
                ForEach(trackers) { t in
                    let here = goals.contains { $0.trackerId == t.id }
                    ChoiceRow(title: t.name, note: here ? "Its goal is already here" : t.goal.map { "Has a goal: \(t.amount($0.target))" } ?? "No goal yet", on: goal.trackerId == t.id) {
                        // Without a target the goal the tracker has is used as it is.
                        goal = GoalDraft(metric: "tracker", trackerId: t.id)
                        if t.goal == nil { goal.target = 1; goal.period = "day" }
                    }.disabled(here)
                }
            } header: { heading("Which tracker") }
        }
        if let t = trackers.first(where: { $0.id == goal.trackerId }) {
            if let own = t.goal {
                let used = GoalDraft(metric: "tracker", target: own.target, period: own.period, atMost: own.atMost, start: own.start, end: own.end, trackerId: t.id, fieldId: own.fieldId)
                Section {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("\(t.name) already has a goal, and this uses it").font(.type(.titleMd))
                        LengthText("\(model.sentence(used)). It is never copied, so a change here also changes the tracker.").font(.type(.bodySm)).foregroundStyle(Color.muted)
                    }
                    if old == nil {
                        Toggle("Change its target", isOn: Binding { goal.target != nil } set: { goal = $0 ? used : GoalDraft(metric: "tracker", trackerId: t.id) })
                    }
                }
            }
            if goal.target != nil {
                Section {
                    Picker("What counts", selection: $goal.fieldId) {
                        // A goal keeps the field it had, so entries can only be chosen while there is none.
                        if t.goal?.fieldId == nil { Text("Entries").tag(String?.none) }
                        ForEach(t.fields.filter { !$0.hidden && ["count", "duration", "number", "derived"].contains($0.type) }) { Text("\($0.name) total").tag(Optional($0.id)) }
                    }
                    direction
                    AmountField(field: t.fields.first { $0.id == goal.fieldId }, value: $goal.target).id("\(t.id) \(goal.fieldId ?? "")")
                } header: { heading("Target") }
                often(["day", "week", "month", "custom"])
            }
        }
    }
}

// MARK: Fields shared with My progress

/// One of several choices, read with its state.
struct ChoiceRow: View {
    let title: String
    var note: String?
    let on: Bool
    let choose: () -> Void
    var body: some View {
        Button(action: choose) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).foregroundStyle(Color.ink)
                    if let note { LengthText(note).font(.type(.bodySm)).foregroundStyle(Color.muted) }
                }.multilineTextAlignment(.leading)
                Spacer(minLength: 8)
                Image(systemName: "checkmark").iconFont(15, weight: .semibold).foregroundStyle(Color.blueInk).opacity(on ? 1 : 0).accessibilityHidden(true)
            }.frame(minHeight: 44).contentShape(Rectangle())
        }.buttonStyle(.borderless).accessibilityElement(children: .combine).accessibilityAddTraits(on ? .isSelected : [])
    }
}
/// A whole number that can be typed or stepped.
struct CountField: View {
    let label: String
    @Binding var value: Int
    let range: ClosedRange<Int>
    var step = 1
    @State private var text = ""
    @FocusState private var typing: Bool
    var body: some View {
        HStack {
            Text(label).accessibilityHidden(true)
            TextField(label, text: $text, prompt: Text("0")).accessibilityLabel(label).numberKeys(decimal: false).multilineTextAlignment(.trailing).focused($typing)
                .frame(minHeight: 44).selectsAll(typing)
            Stepper(label, value: Binding { value } set: { value = $0 }, in: range, step: step).labelsHidden()
        }
        .onAppear { text = String(value) }
        .onChange(of: text) {
            let digits = String(text.filter(\.isNumber).prefix(4))
            if digits != text { text = digits }
            let typed = min(range.upperBound, Int(digits) ?? 0)
            if typed != value { value = typed }
        }
        .onChange(of: value) { if (Int(text) ?? 0) != value { text = String(value) } }
    }
}
/// An amount in the unit the tracker shows. It is kept in the one it stores.
private struct AmountField: View {
    let field: TrackField?
    @Binding var value: Double?
    @State private var text = ""
    @FocusState private var typing: Bool
    var body: some View {
        let unit = field?.displayUnit ?? "", label = unit.isEmpty ? "Amount" : "Amount in \(unit)"
        HStack {
            Text(label).accessibilityHidden(true)
            TextField(label, text: $text, prompt: Text("0")).accessibilityLabel(label).numberKeys(decimal: true).multilineTextAlignment(.trailing).focused($typing).frame(minHeight: 44).selectsAll(typing)
        }
        .onAppear {
            let shown = value ?? 1
            text = (field?.convert(shown) ?? shown).formatted(.number.precision(.fractionLength(0...3)).grouping(.never))
        }
        .onChange(of: text) {
            guard typing else { return }
            let typed = Double(text.replacing(",", with: ".")) ?? 0
            value = field?.convert(typed, storing: true) ?? typed
        }
    }
}
extension View {
    /// The number pad, but on iPad the keyboard that starts with its digits. There the pad is a popover that turns into a keyboard
    /// when a menu opens, which moves the sheet and closes the menu.
    func numberKeys(decimal: Bool) -> some View {
        keyboardType(UIDevice.current.userInterfaceIdiom == .pad ? .numbersAndPunctuation : decimal ? .decimalPad : .numberPad)
    }
}
private extension View {
    /// Typing in a number that was tapped replaces it.
    func selectsAll(_ typing: Bool) -> some View {
        onReceive(NotificationCenter.default.publisher(for: UITextField.textDidBeginEditingNotification)) { note in
            guard let field = note.object as? UITextField else { return }
            Task { @MainActor in if typing || field.isFirstResponder { field.selectAll(nil) } }
        }
    }
}

/// List, tag and priority, each "All" until something is chosen.
struct ScopeFields: View {
    @Environment(Planner.self) private var model
    @Binding var list: String?
    @Binding var tag: String?
    @Binding var priority: String?
    var body: some View {
        let tags = Set(model.state.tasks.filter { $0.deletedAt == nil }.flatMap(\.tags) + [tag].compactMap(\.self)).sorted()
        Picker("List", selection: $list) {
            Text("All").tag(String?.none)
            ForEach(model.state.lists.filter { !$0.archived }) { Text($0.name).tag(Optional($0.id)) }
        }
        Picker("Tag", selection: $tag) {
            Text("All").tag(String?.none)
            ForEach(tags, id: \.self) { Text("#\($0)").tag(Optional($0)) }
        }
        Picker("Priority", selection: $priority) {
            Text("All").tag(String?.none)
            ForEach(["high", "medium", "low", "none"], id: \.self) { Text($0.capitalized).tag(Optional($0)) }
        }
    }
}
/// A first and a last day. Moving one past the other takes it along.
struct DayRange: View {
    @Environment(Planner.self) private var model
    @Binding var start: String?
    @Binding var end: String?
    var body: some View {
        DatePicker("From", selection: day($start) { if let last = end, last < $0 { end = $0 } }, displayedComponents: .date)
        DatePicker("Through", selection: day($end) { if let first = start, first > $0 { start = $0 } }, displayedComponents: .date)
    }
    private func day(_ value: Binding<String?>, _ moved: @escaping (String) -> Void) -> Binding<Date> {
        Binding { value.wrappedValue?.planDate ?? model.now } set: { value.wrappedValue = Dates.day($0); moved(Dates.day($0)) }
    }
}
