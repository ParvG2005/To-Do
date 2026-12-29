import SwiftUI

// A goal says two separate things: how it stands, and how that compares with the period before. They are never one
// number or one colour.

// MARK: Words

func counted(_ n: Int, _ one: String, _ many: String? = nil) -> String { "\(n) " + (n == 1 ? one : many ?? one + "s") }
extension Double {
    /// At most one decimal, and no separators.
    var plain: String { formatted(.number.precision(.fractionLength(0...1)).grouping(.never)) }
    var minutesLabel: String { Int(rounded()).durationLabel }
}
extension String {
    var shortDay: String { planDate?.label("d MMM") ?? self }
}
func span(_ start: String, _ end: String) -> String { start == end ? start.shortDay : "\(start.shortDay) – \(end.shortDay)" }

enum GoalStanding: String { case paused = "Paused", met = "Target met", within = "Within target", over = "Over the target", missed = "Target not met" }

extension Planner {
    private func field(_ trackerId: String?, _ fieldId: String?) -> TrackField? {
        trackerId.flatMap { state.tracking.item($0) }?.fields.first { $0.id == fieldId }
    }
    private func amount(_ trackerId: String?, _ fieldId: String?, _ value: Double) -> String {
        guard let field = field(trackerId, fieldId) else { return value.plain + (value == 1 ? " entry" : " entries") }
        return field.formatted(value) + (field.unit.isEmpty && field.displayUnit.isEmpty ? " " + field.name.lowercased() : "")
    }

    /// "Finish 8 Placement tasks each week": the whole goal in one plain sentence.
    func sentence(_ goal: GoalDraft) -> String {
        let target = goal.target ?? 0
        let often = switch goal.period {
        case "day": "each day"
        case "month": "each month"
        case "custom": if let start = goal.start, let end = goal.end { "from \(start.shortDay) to \(end.shortDay)" } else { "on your dates" }
        default: "each week"
        }
        func about(_ what: String) -> String {
            [goal.priority.flatMap { $0 == "none" ? nil : "\($0)-priority" }, state.folder(goal.listId)?.name, what,
             goal.tag.map { "tagged #\($0)" }, goal.priority == "none" ? "without a priority" : nil].compactMap(\.self).joined(separator: " ")
        }
        switch goal.metric {
        case "deadlines": return target >= 100 ? "Meet every \(about("deadline")) \(often)" : "Meet \(target.plain)% of \(about("deadlines")) \(often)"
        case "planned": return "Plan \(goal.atMost ? "at most" : "at least") \(target.minutesLabel) of \(about("work")) \(often)"
        case "overload": return target == 0 ? "No overloaded days \(often)" : "At most \(counted(Int(target), "overloaded day")) \(often)"
        case "tracker":
            let name = goal.trackerId.flatMap { state.tracking.item($0) }?.name ?? "Tracker"
            return goal.target == nil ? name : "\(name): \(goal.atMost ? "at most" : "at least") \(amount(goal.trackerId, goal.fieldId, target)) \(often)"
        default: return "Finish \(goal.atMost ? "at most " : "")\(target.plain) \(about(target == 1 ? "task" : "tasks")) \(often)"
        }
    }

    /// The period of these dates as it is called today: "this week", "last week", or its dates.
    func called(_ period: String, _ start: String, _ end: String) -> String {
        let today = Dates.day(now)
        guard period != "custom", let next = end.planDate?.daysLater(1), let day = today.planDate else { return span(start, end) }
        if start <= today && today <= end { return period == "day" ? "today" : "this \(period)" }
        let since = Calendar.current.dateComponents([.day], from: next, to: day).day ?? -1
        let last = switch period {
        case "day": since == 0
        case "week": (0...6).contains(since)
        case "month": end < today && Calendar.current.isDate(next, equalTo: day, toGranularity: .month)
        default: false
        }
        return last ? period == "day" ? "yesterday" : "last \(period)" : span(start, end)
    }
    /// The same period up to the point of this one that has been reached.
    func sofar(_ period: String, _ start: String, _ end: String, partial: Bool) -> String {
        let name = called(period, start, end)
        guard partial else { return name }
        return period == "month" || name.contains("–") || name.first?.isNumber == true ? "the same point of \(name)" : "this time \(name)"
    }

    /// "6 of 8 · 75%". A percentage always stands beside what it is out of.
    func progressText(_ goal: Goal) -> String {
        let r = goal.result, percent = r.percent.map { " · \($0)%" } ?? "", of = r.atMost ? " of at most " : " of "
        switch goal.metric {
        case "deadlines":
            guard let outOf = r.outOf, outOf > 0 else { return (r.open.isEmpty ? "No deadlines " : "No deadlines have passed yet ") + "\(called(goal.period, r.start, r.end))" }
            return "\(Int(r.value)) of \(Int(outOf)) met\(percent)"
        case "planned": return r.value.minutesLabel + (r.outOf.map { of + $0.minutesLabel } ?? "") + percent + (r.outOf == nil ? " planned" : "")
        case "overload": return counted(Int(r.value), "day") + (r.outOf.map { of + String(Int($0)) } ?? "")
        case "tracker":
            guard let outOf = r.outOf else { return amount(goal.trackerId, goal.fieldId, r.value) }
            return (field(goal.trackerId, goal.fieldId)?.number(r.value) ?? r.value.plain) + of + amount(goal.trackerId, goal.fieldId, outOf) + percent
        default: return String(Int(r.value)) + (r.outOf.map { of + String(Int($0)) } ?? " finished") + percent
        }
    }

    /// Where a goal stands, or nil while it is simply under way or there is nothing to judge.
    func standing(_ goal: Goal) -> GoalStanding? {
        let r = goal.result
        if goal.paused { return .paused }
        if r.met == true { return .met }
        guard let onTarget = r.onTarget else { return nil }
        if r.atMost { return onTarget ? .within : .over }
        return r.running ? nil : .missed
    }

    /// "2 more than this time last week", apart from whether the target is met.
    func comparedText(_ goal: Goal) -> String? {
        guard let then = goal.compared else { return nil }
        let before = called(goal.period, then.start, then.end)
        if then.nothing {
            return switch goal.metric {
            case "deadlines": "No deadlines \(before)"
            case "planned": "No planned time \(before)"
            default: "Nothing to compare with \(before)"
            }
        }
        let point = sofar(goal.period, then.start, then.end, partial: then.partial)
        if goal.metric == "deadlines" {
            guard let points = then.points, points != 0 else { return "Same as \(point)" }
            return "\(points > 0 ? "Up" : "Down") \(counted(abs(points), "point")) on \(point)"
        }
        let n = abs(then.difference), more = then.difference > 0
        if n == 0 { return "Same as \(point)" }
        let much = switch goal.metric {
        case "planned": "\(n.minutesLabel) \(more ? "more" : "less")"
        case "tracker":
            if let field = field(goal.trackerId, goal.fieldId) { "\(field.formatted(n)) \(more ? "more" : "less")" }
            else { "\(n.plain) \(more ? "more" : "fewer")" }
        default: "\(Int(n)) \(more ? "more" : "fewer")"
        }
        return "\(much) than \(point)"
    }

    /// What the Goals row of Profile says. With no goals it says what to do.
    static func goalsNote(_ goals: [Goal]) -> String {
        let active = goals.filter { !$0.archived }, pinned = active.count(where: \.pinned)
        if active.isEmpty { return "Choose something to follow" }
        if pinned == 0 { return counted(active.count, "goal") + " · Pin one to see it here" }
        return "\(pinned) pinned" + (active.count > pinned ? " of \(active.count)" : "")
    }

    /// What a goal leaves out, for the ones that need a date.
    static func counts(_ metric: String) -> String? {
        switch metric {
        case "finish": "A step counts only when it has a date of its own."
        case "deadlines": "Counts only tasks with a deadline, once it was met or has passed."
        case "planned": "Counts only work with a time of day."
        default: nil
        }
    }

    // MARK: Changes

    func saveGoal(_ draft: GoalDraft) -> Bool {
        guard let data = try? JSONEncoder().encode(draft) else { return false }
        return save(draft.id == nil ? "Goal added" : "Goal changed") { $0.saveGoal(goal: String(decoding: data, as: UTF8.self)) } != nil
    }
    func pin(_ goal: Goal) { _ = save(goal.pinned ? "Goal unpinned" : "Goal pinned") { $0.pinGoal(id: goal.id, pinned: !goal.pinned) } }
    func pause(_ goal: Goal) { _ = save(goal.paused ? "Goal resumed" : "Goal paused") { $0.pauseGoal(id: goal.id, paused: !goal.paused) } }
    func archive(_ goal: Goal) -> Bool {
        save(goal.archived ? "Goal restored" : "Goal archived") { $0.archiveGoal(id: goal.id, archived: !goal.archived) } != nil
    }
    /// Moves a goal to this place among those that are not archived.
    func moveGoal(_ id: String, to: Int, in goals: [Goal]) {
        var ids = goals.filter { !$0.archived }.map(\.id)
        guard let from = ids.firstIndex(of: id), from != to, ids.indices.contains(to) else { return }
        ids.insert(ids.remove(at: from), at: to)
        guard let data = try? JSONEncoder().encode(ids) else { return }
        _ = save("Goals reordered") { $0.orderGoals(ids: String(decoding: data, as: UTF8.self)) }
    }
}

// MARK: A goal in a row

/// A thin bar for the eye only: the numbers always stand beside it.
struct Meter: View {
    let share: Double
    var color = Color.moss
    var body: some View {
        Capsule().fill(Color.tray).frame(height: 6).overlay(alignment: .leading) {
            GeometryReader { area in Capsule().fill(color).frame(width: area.size.width * min(1, max(0, share))) }
        }.accessibilityHidden(true)
    }
}
/// The sentence, the result, how it stands and how it compares, read as one.
struct GoalSummary: View {
    @Environment(Planner.self) private var model
    let goal: Goal
    var title = true
    var body: some View {
        let standing = model.standing(goal)
        VStack(alignment: .leading, spacing: 4) {
            if title { LengthText(model.sentence(goal.draft)).font(.type(.titleMd)) }
            LengthText(model.progressText(goal)).font(.type(.bodyMd))
            if let standing {
                switch standing {
                case .met, .within: Fact(icon: "checkmark.circle.fill", text: standing.rawValue, tint: .moss)
                case .over: Fact(icon: "flag.fill", text: standing.rawValue, tint: .signal)
                case .paused: Fact(icon: "pause.fill", text: standing.rawValue)
                case .missed: Fact(icon: "minus.circle", text: standing.rawValue)
                }
            }
            if let compared = goal.compared, let text = model.comparedText(goal) {
                let difference = compared.nothing ? 0 : compared.points.map(Double.init) ?? compared.difference
                Fact(icon: difference > 0 ? "arrow.up.right" : difference < 0 ? "arrow.down.right" : "arrow.right", text: text)
            }
            if let outOf = goal.result.outOf, outOf > 0 { Meter(share: goal.result.value / outOf, color: standing == .over ? .signal : .moss).padding(.top, 4) }
        }.multilineTextAlignment(.leading).frame(maxWidth: .infinity, alignment: .leading).accessibilityElement(children: .combine)
    }
}

/// Everything that can be done with a goal, apart from moving it.
private struct GoalActions: View {
    @Environment(Planner.self) private var model
    let goal: Goal
    var body: some View {
        Button(goal.pinned ? "Unpin" : "Pin to Profile", systemImage: goal.pinned ? "pin.slash" : "pin") { model.pin(goal) }
        Button(goal.paused ? "Resume" : "Pause", systemImage: goal.paused ? "play" : "pause") { model.pause(goal) }
    }
}

// MARK: Goals

struct GoalsScreen: View {
    @Environment(Planner.self) private var model
    @State private var past = false
    var body: some View {
        let goals = model.goals, active = (goals ?? []).filter { !$0.archived }, archived = (goals ?? []).filter(\.archived)
        VStack(spacing: 0) {
            PageBar(back: model.backTitle(.goals), title: "Goals") {
                Button { model.modal = .editGoal(nil) } label: { Image(systemName: "plus").iconFont(20).frame(width: 44, height: 44, alignment: .trailing) }.accessibilityLabel("New goal")
            }.padding(.horizontal, 20)
            List {
                if goals != nil, active.isEmpty {
                    VStack(alignment: .leading, spacing: 12) {
                        Text("No goals yet").typeStyle(.headlineSm)
                        Text("Choose something to follow, like finishing 8 tasks each week.").foregroundStyle(Color.muted)
                        Button { model.modal = .editGoal(nil) } label: { Text("New goal").fullButton() }.buttonStyle(.borderless)
                    }.padding(.vertical, 8).listRowBackground(Color.sheet)
                }
                ForEach(active) { goal in row(goal, active) }
                    .onMove { from, to in
                        guard let from = from.first else { return }
                        model.moveGoal(active[from].id, to: to > from ? to - 1 : to, in: active)
                    }.moveDisabled(active.count < 2)
                if !archived.isEmpty {
                    Section {
                        if past {
                            ForEach(archived) { goal in
                                VStack(alignment: .leading, spacing: 4) {
                                    LengthText(model.sentence(goal.draft)).foregroundStyle(Color.muted)
                                    Button { _ = model.archive(goal) } label: { Text("Unarchive").foregroundStyle(Color.blueInk).frame(minHeight: 44).contentShape(Rectangle()) }.buttonStyle(.borderless)
                                        .accessibilityLabel("Unarchive \(model.sentence(goal.draft).inWords)")
                                }.listRowBackground(Color.sheet)
                            }
                        }
                    } header: {
                        Button { past.toggle() } label: {
                            HStack {
                                Text("Archived · \(archived.count)").sectionText()
                                Spacer()
                                Image(systemName: past ? "chevron.up" : "chevron.down").iconFont(13).foregroundStyle(Color.muted).accessibilityHidden(true)
                            }.frame(minHeight: 44).contentShape(Rectangle())
                        }.buttonStyle(.plain).accessibilityValue(past ? "Expanded" : "Collapsed").textCase(nil)
                    }
                }
            }.listStyle(.insetGrouped).scrollContentBackground(.hidden)
        }.font(.bodyText()).foregroundStyle(Color.ink).background(Color.paper)
            .task(id: model.changes) { await model.readGoals() }
    }
    private func row(_ goal: Goal, _ all: [Goal]) -> some View {
        let at = all.firstIndex(of: goal) ?? 0, sentence = model.sentence(goal.draft)
        return HStack(alignment: .top, spacing: 4) {
            Button { model.path.append(.goal(goal.id)) } label: {
                VStack(alignment: .leading, spacing: 6) {
                    GoalSummary(goal: goal)
                    if goal.pinned { Fact(icon: "pin.fill", text: "Pinned to Profile") }
                }.contentShape(Rectangle()).accessibilityElement(children: .combine)
            }.buttonStyle(.borderless)
            Menu {
                Button("Edit", systemImage: "pencil") { model.modal = .editGoal(goal.id) }
                GoalActions(goal: goal)
                if at > 0 { Button("Move up", systemImage: "arrow.up") { model.moveGoal(goal.id, to: at - 1, in: all) } }
                if at < all.count - 1 { Button("Move down", systemImage: "arrow.down") { model.moveGoal(goal.id, to: at + 1, in: all) } }
                Button("Archive", systemImage: "archivebox") { _ = model.archive(goal) }
            } label: { Image(systemName: "ellipsis").iconFont(18).foregroundStyle(Color.muted).frame(width: 44, height: 44).contentShape(Rectangle()) }
                .accessibilityLabel("Options for \(sentence)")
        }.padding(.vertical, 4).foregroundStyle(Color.ink).listRowBackground(Color.sheet)
    }
}

/// One goal with the tasks behind its numbers, and what is left to choose from.
struct GoalScreen: View {
    @Environment(Planner.self) private var model
    let id: String
    var body: some View {
        let goal = model.goals?.first { $0.id == id }
        ScrollView {
            VStack(alignment: .leading, spacing: 10) {
                PageBar(back: model.backTitle(.goal(id)), title: "Goal") {
                    if let goal {
                        BarButton(title: "Edit") { model.modal = .editGoal(id) }
                        Menu {
                            GoalActions(goal: goal)
                            Button(goal.archived ? "Unarchive" : "Archive", systemImage: "archivebox") { if model.archive(goal), !goal.archived { model.path.removeLast() } }
                        } label: { Image(systemName: "ellipsis").iconFont(18).frame(width: 44, height: 44, alignment: .trailing) }.accessibilityLabel("More")
                    }
                }
                if let goal { content(goal) }
                else if model.goals != nil { Text("This goal isn’t available.").foregroundStyle(Color.muted) }
            }.padding(.horizontal, 20).padding(.bottom, 32)
        }.foregroundStyle(Color.ink).background(Color.paper)
            .task(id: model.changes) { await model.readGoals() }
    }
    @ViewBuilder private func content(_ goal: Goal) -> some View {
        let r = goal.result
        LengthText(model.sentence(goal.draft)).typeStyle(.headlineMd).fixedSize(horizontal: false, vertical: true).accessibilityAddTraits(.isHeader).padding(.vertical, 8)
        GoalSummary(goal: goal, title: false).padding(14).surface()
        if let counts = Planner.counts(goal.metric) { Text(counts).font(.type(.bodySm)).foregroundStyle(Color.muted) }
        if let trackerId = goal.trackerId {
            PageLink(title: "Open \(model.state.tracking.item(trackerId)?.name ?? "Tracker")", note: counted(r.ids.count, "entry", "entries")) { model.path.append(.tracker(trackerId)) }.surface()
        } else {
            let waiting = goal.metric == "finish" && r.running && r.met != true
            ItemPanel(title: "Left to choose from", ids: r.open, none: waiting ? "Nothing is waiting. Add a task or plan one for these dates." : nil, plans: true)
            switch goal.metric {
            case "deadlines": ItemPanel(title: "Met", ids: r.ids, done: true)
            case "planned": ItemPanel(title: "Planned", ids: r.ids)
            case "overload": ItemPanel(title: "Overloaded days", ids: r.ids)
            default: ItemPanel(title: "Finished", ids: r.ids, done: true)
            }
        }
    }
}

// MARK: The items behind a number

/// The items behind a number, under a heading with how many they are. Each opens where it can be moved.
struct ItemPanel: View {
    let title: String
    let ids: [String]
    /// What stands here when there are none. Without it the whole part is left out.
    var none: String?
    var plans = false, done = false
    /// The dates of repeating tasks that are done, when it isn't all of them.
    var finished = Set<String>()
    var body: some View {
        if !ids.isEmpty || none != nil {
            HStack { Text(title); Spacer(); if !ids.isEmpty { Text(String(ids.count)) } }.sectionLabel().accessibilityElement(children: .combine).padding(.top, 14)
            if ids.isEmpty { Text(none ?? "").font(.type(.bodyMd)).foregroundStyle(Color.muted) }
            else {
                LazyVStack(spacing: 0) {
                    ForEach(ids, id: \.self) { id in
                        if id != ids.first { Divider() }
                        ItemLine(id: id, plans: plans, done: done || finished.contains(id))
                    }
                }.surface()
            }
        }
    }
}
/// A task, one date of a repeating task ("task@date"), or a day. Whether a date is done is not in the task itself.
struct ItemLine: View {
    @Environment(Planner.self) private var model
    let id: String
    var plans = false, done = false
    var body: some View {
        let parts = id.split(separator: "@", maxSplits: 1).map(String.init), task = model.state.item(parts[0])
        let date = parts.count > 1 ? String(parts[1].prefix(10)) : nil
        if let day = id.planDate { PageLink(title: day.label("EEEE d MMM"), icon: "calendar") { model.path.append(.progressTasks("day:\(id)", ProgressRequest())) } }
        else if let task {
            let finished = task.done || done
            let note = [model.state.folder(task.listId)?.name, date?.planDate?.label("EEE d MMM"), date == nil ? task.deadline?.label(model.now, model.state.settings.timeFormat) : nil]
                .compactMap(\.self).joined(separator: " · ")
            HStack(spacing: 0) {
                PageLink(title: task.title, note: note.isEmpty ? nil : note, icon: finished ? "checkmark.circle.fill" : nil, iconLabel: "Done") { model.path.append(.item(task.id)) }
                // Planning from here would be for every date. The row opens the task, where one date can be changed.
                if plans, !finished, date == nil {
                    Button { model.modal = .schedule([task.id]) } label: { Image(systemName: "calendar.badge.plus").iconFont(18).foregroundStyle(Color.blueInk).frame(width: 48, height: 48).contentShape(Rectangle()) }
                        .accessibilityLabel("Plan time for \(task.title)")
                }
            }
        } else {
            PageLink(title: model.state.tasks.first { $0.id == parts[0] }?.title ?? "Deleted task", note: "In Recently Deleted", icon: "trash") { model.path.append(.trash) }
        }
    }
}
