import SwiftUI

/// One search over tasks, lists, tags, templates and trackers. With `smart` it changes the filter of that Smart List.
struct SearchScreen: View {
    @Environment(Planner.self) private var model
    @Environment(\.dismiss) private var dismiss
    var smart: SmartList?
    @State private var desk: SearchDesk
    @State private var naming = false
    @State private var name = ""
    init(smart: SmartList? = nil) {
        self.smart = smart
        _desk = State(initialValue: SearchDesk(smart?.filter ?? SearchFilter()))
    }
    var body: some View {
        VStack(spacing: 0) {
            if model.selecting {
                SearchSelection(desk: desk).padding(.horizontal, 20)
            } else {
                if let smart {
                    PageBar(back: "Back", title: "Change filter") { SaveFilter(desk: desk, id: smart.id) }.padding(.horizontal, 20)
                    Text(smart.name).font(.type(.bodyMd)).foregroundStyle(Color.muted).padding(.horizontal, 20).frame(maxWidth: .infinity, alignment: .leading)
                }
                SearchField(desk: desk, takesFocus: smart == nil).padding(.horizontal, 20).padding(.vertical, 8)
                SearchFilters(desk: desk)
            }
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 0) {
                    if desk.blank { SearchStart(desk: desk, all: smart == nil) }
                    else { SearchFindings(desk: desk, save: smart == nil ? { name = ""; naming = true } : nil) }
                    OrbClearance()
                }.padding(.horizontal, 20)
            }.scrollDismissesKeyboard(.interactively)
        }
        .background(Color.paper)
        .background { SearchWork(desk: desk) }
        .alert("Save as Smart List", isPresented: $naming) {
            TextField("Name", text: $name)
            Button("Save") { _ = model.saveSmart(name, desk.filter) }.disabled(name.clean.isEmpty)
            Button("Cancel", role: .cancel) {}
        }
    }
}
/// Asks again when the filter, the library or the minute changes. Apart from the rows, which only follow the answer.
struct SearchWork: View {
    private struct Asking: Hashable { let filter: SearchFilter; let change, minute: Int; let unlocked: Bool }
    @Environment(Planner.self) private var model
    let desk: SearchDesk
    var body: some View {
        Color.clear.accessibilityHidden(true)
            .task(id: Asking(filter: desk.filter, change: model.changes, minute: Int(model.now.timeIntervalSince1970 / 60), unlocked: model.state.unlocked)) {
                await desk.find(desk.filter, model)
            }
    }
}
private struct SaveFilter: View {
    @Environment(Planner.self) private var model
    @Environment(\.dismiss) private var dismiss
    let desk: SearchDesk
    let id: String
    var body: some View {
        BarButton(title: "Save") { if model.changeFilter(id, desk.filter) { dismiss() } }.disabled(desk.filter.isEmpty)
    }
}
private struct SearchSelection: View {
    @Environment(Planner.self) private var model
    let desk: SearchDesk
    var body: some View {
        let found = desk.results(model).map { ($0.tasks + $0.unestimated).compactMap { model.tasksById[$0.id] } }
        let items = desk.blank ? model.state.visible : found ?? []
        SelectionHeader(items: items)
            // What no longer fits after a change isn't selected any more.
            .onChange(of: items.map(\.id)) { _, ids in
                model.selected.formIntersection(ids)
                if ids.isEmpty { model.deselect() }
            }
    }
}

// MARK: The words

private struct SearchField: View {
    @Environment(Planner.self) private var model
    @Environment(\.dismiss) private var dismiss
    @Bindable var desk: SearchDesk
    let takesFocus: Bool
    @FocusState private var focused: Bool
    var body: some View {
        HStack(spacing: 16) {
            HStack(spacing: 10) {
                Image(systemName: "magnifyingglass").foregroundStyle(Color.muted).accessibilityHidden(true)
                TextField("Search tasks and notes", text: $desk.filter.query)
                    .focused($focused).submitLabel(.search).autocorrectionDisabled()
                    .textInputAutocapitalization(.never).accessibilityIdentifier("TaskSearch")
                if !desk.filter.query.isEmpty {
                    Button { desk.filter.query = ""; focused = true } label: {
                        Image(systemName: "xmark.circle.fill").iconFont(22).foregroundStyle(Color.muted.opacity(0.75)).frame(width: 44, height: 44)
                    }.accessibilityLabel("Clear search")
                }
            }
            .padding(.leading, 16).frame(minHeight: 44).background(Color.tray, in: Capsule())
            .overlay(Capsule().strokeBorder(focused ? Color.blueInk : Color.line, lineWidth: 1).allowsHitTesting(false))
            if takesFocus { Button("Cancel") { dismiss() }.frame(minHeight: 44) }
        }
        // The field must really own the keyboard when Search opens: the first keystrokes go to it.
        .onAppear { if takesFocus, !desk.tookFocus, !model.selecting { focused = true } }
        .task {
            guard takesFocus, !desk.tookFocus else { return }
            desk.tookFocus = true
            // Only when the push transition dropped the request above: ask again once it has landed.
            try? await Task.sleep(for: .milliseconds(400))
            if !focused, desk.filter.isEmpty, !model.selecting, model.modal == nil, model.path.last == .search { focused = true }
        }
    }
}

// MARK: Filters

private struct SearchFilters: View {
    @Environment(Planner.self) private var model
    @Bindable var desk: SearchDesk
    @State private var choosingDates = false
    @State private var askingTime = false
    @State private var time = ""
    @Environment(\.scenePhase) private var phase
    var body: some View {
        let filter = desk.filter
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                choice("Status", Planner.statuses.first { $0.0 == filter.status }?.1, clear: { desk.filter.status = nil }) {
                    ForEach(Planner.statuses, id: \.0) { id, name in Button(name) { desk.filter.status = id } }
                }
                choice("List", filter.listId.map(model.listName), clear: { desk.filter.listId = nil }) {
                    Button("Inbox") { desk.filter.listId = SearchFilter.inbox }
                    ForEach(model.state.folders.filter { !$0.isPrivate || model.state.unlocked }) { list in Button(list.name) { desk.filter.listId = list.id } }
                }
                choice("Tag", filter.tag.map { "#" + $0 }, clear: { desk.filter.tag = nil }) { TagChoices { desk.filter.tag = $0 } }
                choice("Date", Planner.dates(filter), clear: { dates() }) {
                    ForEach([1, 7, 30], id: \.self) { days in Button(Planner.nextDays(days)) { dates(days: days) } }
                    Button("Choose dates…") { choosingDates = true }
                }
                choice("Priority", filter.priority?.capitalized, clear: { desk.filter.priority = nil }) {
                    ForEach(["high", "medium", "low", "none"], id: \.self) { value in Button(value.capitalized) { desk.filter.priority = value } }
                }
                choice("Length", Planner.length(filter), clear: { length() }) {
                    ForEach([15, 30, 45, 60, 120], id: \.self) { n in Button(n.durationLabel + " available") { length(minutes: n) }.accessibilityLabel("\(n.durationLabel) available".inWords) }
                    Button("Other time…") { time = ""; askingTime = true }
                    Divider()
                    Button("Length is set") { length(estimated: true) }
                    Button("No length yet") { length(estimated: false) }
                }
                if filter.narrows { Button("Clear filters") { desk.filter = SearchFilter(query: filter.query) }.frame(minHeight: 44) }
            }.padding(.horizontal, 20)
        }.padding(.bottom, 8)
            .alert("How much time do you have?", isPresented: $askingTime) {
                TextField("Minutes", text: $time).numberKeys(decimal: false)
                Button("Show") { if let minutes = minutesTyped(time) { length(minutes: minutes) } }.disabled(minutesTyped(time) == nil)
                Button("Cancel", role: .cancel) {}
            } message: { Text("Enter 1 to 1440 minutes.") }
            .sheet(isPresented: $choosingDates) {
                SearchDates(filter: $desk.filter, now: model.now, firstWeekday: model.state.settings.firstWeekday)
                    .presentationDetents([.medium, .large]).presentationBackground(Color.paper).privacyShield(phase)
            }
    }
    private func dates(days: Int? = nil) { desk.filter.days = days; desk.filter.start = nil; desk.filter.end = nil }
    private func length(minutes: Int? = nil, estimated: Bool? = nil) { desk.filter.minutes = minutes; desk.filter.estimated = estimated }

    /// The menu stays where it is once something is chosen: one that goes away while it closes leaves its animation unfinished.
    private func choice(_ label: String, _ chosen: String?, clear: @escaping () -> Void, @ViewBuilder options: () -> some View) -> some View {
        HStack(spacing: 0) {
            Menu(content: options) {
                HStack(spacing: 8) {
                    Text(chosen.map { label == "Date" || label == "Length" ? $0 : "\(label): \($0)" } ?? label)
                    if chosen == nil { Image(systemName: "chevron.down").iconFont(10, weight: .semibold) }
                }.padding(.leading, 14).padding(.trailing, chosen == nil ? 14 : 2).frame(minHeight: 44).contentShape(Rectangle())
            }.accessibilityLabel(chosen.map { "\(label): \($0.inWords)" } ?? label)
            if let chosen {
                Button(action: clear) { Image(systemName: "xmark").iconFont(10, weight: .semibold).frame(minWidth: 40, minHeight: 44).contentShape(Rectangle()) }
                    .accessibilityLabel("Clear \(label) filter, \(chosen.inWords)")
            }
        }
        .font(.bodyText(13, bold: true)).foregroundStyle(chosen == nil ? Color.ink : Color.blueInk)
        .background(chosen == nil ? Color.sheet : Color.wash, in: Capsule().inset(by: 4))
        .overlay(Capsule().inset(by: 4).strokeBorder(chosen == nil ? Color.line : Color.blueInk, lineWidth: 0.7).allowsHitTesting(false))
    }
}
/// Apart, so the tags of the whole library aren't gathered while someone types.
private struct TagChoices: View {
    @Environment(Planner.self) private var model
    let choose: (String) -> Void
    var body: some View {
        let tags = Set(model.state.visible.flatMap(\.tags)).sorted { $0.localizedStandardCompare($1) == .orderedAscending }
        if tags.isEmpty { Text("None yet") }
        ForEach(tags, id: \.self) { tag in Button("#" + tag) { choose(tag) } }
    }
}
private struct SearchDates: View {
    @Environment(\.dismiss) private var dismiss
    @Binding var filter: SearchFilter
    @State private var from: Date
    @State private var through: Date
    private var calendar: Calendar

    init(filter: Binding<SearchFilter>, now: Date, firstWeekday: Int) {
        _filter = filter
        _from = State(initialValue: filter.wrappedValue.start?.planDate ?? now)
        _through = State(initialValue: filter.wrappedValue.end?.planDate ?? now)
        calendar = .autoupdatingCurrent
        if firstWeekday > 0 { calendar.firstWeekday = firstWeekday }
    }
    var body: some View {
        VStack(spacing: 20) {
            HStack {
                Button("Cancel") { dismiss() }
                Spacer()
                Text("Dates").font(.head(20)).accessibilityAddTraits(.isHeader)
                Spacer()
                Button("Apply") {
                    filter.days = nil
                    filter.start = Dates.day(from)
                    filter.end = Dates.day(through)
                    dismiss()
                }
            }.frame(minHeight: 44)
            DatePicker("From", selection: $from, displayedComponents: .date).onChange(of: from) { if through < from { through = from } }
            DatePicker("Through", selection: $through, in: from..., displayedComponents: .date)
            Text("Shows tasks with a deadline or a work block in this range.")
                .font(.bodyText(14)).foregroundStyle(Color.muted).frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(20).environment(\.calendar, calendar).tint(Color.blueInk)
    }
}

// MARK: Before anything is asked

/// What was opened from here last, and every task by its list.
private struct SearchStart: View {
    private struct Reading: Hashable { let change: Int; let unlocked: Bool }
    @Environment(Planner.self) private var model
    let desk: SearchDesk
    let all: Bool
    @State private var recent = [RecentItem]()
    var body: some View {
        if !model.selecting, !recent.isEmpty {
            HStack {
                Text("Recent").sectionLabel()
                Spacer()
                Button { recent = []; model.forgetRecent() } label: { Text("Clear").font(.type(.labelLg)).foregroundStyle(Color.blueInk).frame(minWidth: 44, minHeight: 44).contentShape(Rectangle()) }
                    .accessibilityLabel("Clear recent")
            }
            VStack(spacing: 0) {
                ForEach(recent, id: \.key) { item in
                    if item.key != recent.first?.key { Divider() }
                    PageLink(title: item.kind == "tag" ? "#" + item.name : item.name, icon: SearchKind.icon(item.kind)) {
                        if item.kind == "tag" { desk.filter = SearchFilter(tag: item.id) } else { model.path.append(SearchKind.page(item.kind, item.id)) }
                    }
                }
            }.surface()
        }
        HiddenLists()
        Color.clear.frame(height: 0).task(id: Reading(change: model.changes, unlocked: model.state.unlocked)) { recent = await model.readRecent() }
        if all { tasks }
        else { Text("Find tasks by their words, or choose a filter.").foregroundStyle(Color.muted).padding(.vertical, 12) }
    }
    @ViewBuilder private var tasks: some View {
        let byList = Dictionary(grouping: model.state.visible) { $0.listId ?? SearchFilter.inbox }
        if byList.isEmpty {
            Text("Find tasks, lists, tags, templates and trackers by their words, or choose a filter.").foregroundStyle(Color.muted).padding(.vertical, 12)
        } else if !model.selecting {
            HStack {
                Text("All tasks").sectionText()
                Spacer()
                Button("Select") { model.selecting = true }.frame(minHeight: 44).font(.type(.labelLg)).foregroundStyle(Color.blueInk)
            }.padding(.top, 8)
        }
        if let inbox = byList[SearchFilter.inbox] { group("Inbox", .muted, inbox) }
        ForEach(model.state.folders) { list in if let items = byList[list.id] { group(list.name, .folder(list.color), items) } }
    }
    @ViewBuilder private func group(_ name: String, _ color: Color, _ items: [Item]) -> some View {
        HStack(spacing: 8) {
            RoundedRectangle(cornerRadius: 2).fill(color).frame(width: 10, height: 10).accessibilityHidden(true)
            Text(name).sectionLabel()
        }.padding(.leading, 2).padding(.top, 12).padding(.bottom, 8)
        ForEach(Array(items.enumerated()), id: \.element.id) { index, item in
            TaskLine(item: item).rowSurface(first: index == 0, last: index == items.count - 1)
        }
    }
}
private enum SearchKind {
    static func icon(_ kind: String) -> String {
        switch kind {
        case "list": "folder"
        case "tag": "number"
        case "template": "doc.on.doc"
        case "tracker": "chart.line.uptrend.xyaxis"
        default: "checkmark.circle"
        }
    }
    static func page(_ kind: String, _ id: String) -> Page {
        switch kind {
        case "list": .folder(id)
        case "template": .template(id)
        case "tracker": .tracker(id)
        default: .item(id)
        }
    }
}
private struct HiddenLists: View {
    @Environment(Planner.self) private var model
    var body: some View {
        let count = model.state.unlocked || model.selecting ? 0 : model.state.folders.count(where: \.isPrivate)
        if count > 0 {
            HStack {
                Image(systemName: "lock").accessibilityHidden(true)
                Text(counted(count, "private list") + " hidden")
                Spacer()
                Button("Unlock") { Task { await model.unlock() } }.foregroundStyle(Color.blueInk).frame(minWidth: 44, minHeight: 44)
            }.font(.bodyText(14)).foregroundStyle(Color.muted).padding(.top, 8)
        }
    }
}

// MARK: What was found

/// What was found, by kind. Tasks keep the order of the answer; those with the same way to them stand under it once.
struct SearchFindings: View {
    @Environment(Planner.self) private var model
    let desk: SearchDesk
    /// Offers to keep the filter as a Smart List.
    var save: (() -> Void)?
    /// A Smart List holds tasks and nothing else.
    var onlyTasks = false
    var body: some View {
        if let found = desk.results(model), let filter = desk.answer?.filter {
            let tasks = found.tasks.filter { model.tasksById[$0.id] != nil }, unknown = found.unestimated.filter { model.tasksById[$0.id] != nil }
            let total = tasks.count + unknown.count + (onlyTasks ? 0 : found.lists.count + found.tags.count + found.templates.count + found.trackers.count)
            if total == 0 { nothing(filter) }
            else if !model.selecting {
                ViewThatFits(in: .horizontal) {
                    HStack { sum(total); Spacer(minLength: 12); buttons(!tasks.isEmpty) }
                    VStack(alignment: .leading, spacing: 0) { sum(total); buttons(!tasks.isEmpty) }
                }
            }
            rows(filter.minutes.map { "Fits in " + $0.durationLabel } ?? "Tasks", tasks, filter)
            rows("No length yet", unknown, filter, measure: true)
            if !onlyTasks && !model.selecting {
                lines("Lists", "list", found.lists.map { ($0, model.listName($0)) }, filter)
                lines("Tags", "tag", found.tags.map { ($0, "#" + $0) }, filter)
                lines("Templates", "template", found.templates.map { ($0.id, $0.name) }, filter)
                lines("Trackers", "tracker", found.trackers.compactMap { id in model.state.tracking.item(id).map { (id, model.state.tracking.displayName($0)) } }, filter)
                HiddenLists()
            }
        } else { Text("Searching…").font(.bodyText(14)).foregroundStyle(Color.muted).padding(.vertical, 12) }
    }
    private func sum(_ total: Int) -> some View { Text(counted(total, "result")).font(.bodyText(14)).foregroundStyle(Color.muted).padding(.vertical, 12) }
    private func buttons(_ selects: Bool) -> some View {
        HStack(spacing: 20) {
            if let save { Button("Save as Smart List", action: save).frame(minHeight: 44).foregroundStyle(Color.blueInk) }
            if selects { Button("Select") { model.selecting = true }.frame(minHeight: 44) }
        }.font(.type(.labelLg)).foregroundStyle(Color.blueInk)
    }
    private func nothing(_ filter: SearchFilter) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Nothing found").font(.type(.titleMd))
            Text(onlyTasks ? "Tasks appear here when they fit: \(model.words(filter))." : "Try fewer words or filters.").foregroundStyle(Color.muted)
            if !onlyTasks { Button("Clear search") { desk.filter = SearchFilter() }.frame(minHeight: 44).foregroundStyle(Color.blueInk) }
            if let save, filter.narrows { Button("Save as Smart List", action: save).frame(minHeight: 44).foregroundStyle(Color.blueInk) }
        }.foregroundStyle(Color.ink).padding(.vertical, 16)
    }
    private func open(_ kind: String, _ id: String, _ filter: SearchFilter) {
        Task { await model.remember(kind, id, filter.query) }
        if kind == "tag" { desk.filter = SearchFilter(tag: id) } else { model.path.append(SearchKind.page(kind, id)) }
    }
    @ViewBuilder private func rows(_ title: String, _ hits: [SearchHit], _ filter: SearchFilter, measure: Bool = false) -> some View {
        if !hits.isEmpty {
            LengthText("\(title) · \(hits.count)").sectionLabel().padding(.top, 8)
            ForEach(Array(hits.enumerated()), id: \.element.id) { index, hit in
                if let item = model.tasksById[hit.id] {
                    let first = index == 0 || !together(hits[index - 1], hit), last = index == hits.count - 1 || !together(hit, hits[index + 1])
                    if first { Text(model.way(hit)).font(.bodyText(13)).foregroundStyle(Color.muted).padding(.top, 10).padding(.bottom, 6).accessibilityAddTraits(.isHeader) }
                    HStack(spacing: 0) {
                        TaskLine(item: item, query: filter.query, extra: LineExtra(open: { open("task", item.id, filter) }))
                        if measure && !model.selecting {
                            Button { model.modal = .length(item.id) } label: { Image(systemName: "hourglass").iconFont(17).foregroundStyle(Color.blueInk).frame(width: 48, height: 48).contentShape(Rectangle()) }
                                .buttonStyle(.borderless).accessibilityLabel("Set the length of \(item.title)")
                        }
                    }.rowSurface(first: first, last: last)
                }
            }
        }
    }
    /// In the same place, so the way there is said once.
    private func together(_ a: SearchHit, _ b: SearchHit) -> Bool { a.parents == b.parents && model.tasksById[a.id]?.listId == model.tasksById[b.id]?.listId }
    @ViewBuilder private func lines(_ title: String, _ kind: String, _ found: [(id: String, name: String)], _ filter: SearchFilter) -> some View {
        if !found.isEmpty {
            Text("\(title) · \(found.count)").sectionLabel().padding(.top, 18).padding(.bottom, 8)
            VStack(spacing: 0) {
                ForEach(found, id: \.id) { id, name in
                    if id != found.first?.id { Divider() }
                    PageLink(title: name, icon: SearchKind.icon(kind)) { open(kind, id, filter) }
                }
            }.surface()
        }
    }
}

// MARK: How long a task takes

struct LengthRow: View {
    @Environment(Planner.self) private var model
    let item: Item
    var body: some View {
        Button { model.modal = .length(item.id) } label: {
            HStack {
                Label("Length", systemImage: "hourglass").foregroundStyle(Color.ink)
                Spacer(minLength: 12)
                LengthText(item.estimateMin?.durationLabel ?? item.plannedMin.map { $0.durationLabel + " planned" } ?? "Not set").foregroundStyle(item.estimateMin == nil ? Color.muted : Color.blueInk)
                if !model.isArchived { Image(systemName: "chevron.right").iconFont(13, weight: .semibold).foregroundStyle(Color.muted).accessibilityHidden(true) }
            }.padding(.horizontal, 14).frame(minHeight: 52).contentShape(Rectangle())
        }.buttonStyle(.plain).surface().disabled(model.isArchived)
    }
}
/// One tap for the usual lengths, or any other number of minutes.
struct LengthSheet: View {
    static let usual = [15, 30, 45, 60, 90, 120]
    @Environment(Planner.self) private var model
    @Environment(\.dismiss) private var dismiss
    let id: String
    @State private var typed = ""
    var body: some View {
        let item = model.tasksById[id], minutes = minutesTyped(typed)
        EditorForm(title: "Length", enabled: minutes != nil, save: { model.setLength(id, minutes) }, changed: !typed.isEmpty, isPrivate: !model.state.isPublic([id])) {
            Section {
                Text(item?.title ?? "").font(.type(.titleMd))
                MinuteChoices(usual: Self.usual, chosen: item?.estimateMin) { if model.setLength(id, $0) { dismiss() } }
            } header: { Text("How long will it take?") }
            Section { MinuteField(typed: $typed) }
            if item?.estimateMin != nil { Button("Remove length", role: .destructive) { if model.setLength(id, nil) { dismiss() } }.foregroundStyle(Color.signal) }
        }.presentationDetents([.medium, .large])
    }
}
struct MinuteChoices: View {
    let usual: [Int]
    let chosen: Int?
    let choose: (Int) -> Void
    var body: some View {
        Wrap {
            ForEach(usual, id: \.self) { n in
                Button { choose(n) } label: { Text(n.durationLabel).chip(active: chosen == n).frame(minHeight: 44).contentShape(Rectangle()) }
                    .buttonStyle(.borderless).accessibilityLabel(n.durationLabel.inWords).accessibilityAddTraits(chosen == n ? .isSelected : [])
            }
        }
    }
}
struct MinuteField: View {
    @Binding var typed: String
    @FocusState private var focused: Bool
    var body: some View {
        HStack {
            Text("Other length")
            TextField("Minutes", text: $typed).numberKeys(decimal: false).multilineTextAlignment(.trailing).focused($focused).accessibilityLabel("Minutes")
        }
        // What stands there is replaced by what is typed: a tap beside the number would put the new digits in front of it.
        .onChange(of: focused) {
            guard focused, !typed.isEmpty else { return }
            Task { UIApplication.shared.sendAction(#selector(UIResponder.selectAll(_:)), to: nil, from: nil, for: nil) }
        }
        if !typed.isEmpty, minutesTyped(typed) == nil { Text("Enter 1 to 1440 minutes.").font(.type(.bodySm)).foregroundStyle(Color.signal) }
    }
}
