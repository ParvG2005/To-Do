import SwiftUI

/// Search history is limited to this foreground session and successful public queries.
/// Re-check visibility before showing a term if its matching tasks have since moved.
@MainActor @Observable private final class RecentSearches {
    static let session = RecentSearches()
    private var terms: [(query: String, match: String)] = []
    @ObservationIgnored private var backgroundObserver: NSObjectProtocol?

    private init() {
        backgroundObserver = NotificationCenter.default.addObserver(
            forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main
        ) { [weak self] _ in MainActor.assumeIsolated { self?.clear() } }
    }

    func visible(in tasks: [Item]) -> [String] {
        guard !terms.isEmpty else { return [] }
        let byID = Dictionary(uniqueKeysWithValues: tasks.map { ($0.id, $0) })
        return terms.compactMap { term in
            guard let item = byID[term.match],
                  item.title.localizedStandardContains(term.query) ||
                  item.notes.localizedStandardContains(term.query) else { return nil }
            return term.query
        }
    }

    func save(_ query: String, matching task: Item) {
        terms.removeAll { $0.query.localizedCaseInsensitiveCompare(query) == .orderedSame }
        terms.insert((query, task.id), at: 0)
        terms = Array(terms.prefix(6))
    }

    func clear() { terms.removeAll() }
}

struct SearchScreen: View {
    @Environment(Planner.self) private var model
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @FocusState private var focused: Bool
    @State private var query = ""
    @State private var folder = ""
    @State private var tag = ""
    @State private var priority = ""
    @State private var status = ""
    @State private var range: ClosedRange<Date>?
    @State private var choosingDates = false
    @State private var showHistory = false
    @State private var history = RecentSearches.session
    @State private var autoFocused = false
    @State private var retriedFocus = false

    private static let inbox = "__inbox__"
    private var term: String { query.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var hasFilters: Bool {
        !folder.isEmpty || !tag.isEmpty || !priority.isEmpty || !status.isEmpty || range != nil
    }

    private var folders: [TaskFolder] {
        model.state.folders.filter { !$0.isPrivate || model.state.unlocked }
    }

    private func matches(_ item: Item) -> Bool {
        if !term.isEmpty && !item.title.localizedStandardContains(term)
            && !item.notes.localizedStandardContains(term) { return false }
        if !folder.isEmpty && (item.listId ?? Self.inbox) != folder { return false }
        if !priority.isEmpty && priority != item.priority { return false }
        if !tag.isEmpty && !item.tags.contains(tag) { return false }
        if let range, !Self.dated(item, in: range) { return false }
        switch status {
        case "Ready": return item.ready
        case "Blocked": return !item.done && !item.blockedBy.isEmpty
        case "Open": return !item.done
        case "Done": return item.done
        case "Overdue": return !item.done && item.deadline?.overdue(at: model.now) == true
        case "Unplanned": return item.deadline == nil && item.blocks.isEmpty
        default: return true
        }
    }

    /// 06 Search: date filter = deadline within the range, and (Phase 2) any work block on a day in the range.
    /// A multi-day block matches when any of its days falls in the range.
    static func dated(_ item: Item, in range: ClosedRange<Date>, calendar: Calendar = .autoupdatingCurrent) -> Bool {
        if let due = item.deadline, range.contains(calendar.startOfDay(for: due.localDate)) { return true }
        return item.blocks.contains { block in
            let first = calendar.startOfDay(for: block.start.localDate)
            let last = calendar.date(byAdding: .day, value: max(block.days, 1) - 1, to: first) ?? first
            return first <= range.upperBound && last >= range.lowerBound
        }
    }

    var body: some View {
        let tasks = model.state.visible
        let results = tasks.filter(matches)
        let byList = Dictionary(grouping: results) { $0.listId ?? Self.inbox }
        let privateIDs = Set(model.state.folders.filter(\.isPrivate).map(\.id))
        let publicTasks = tasks.filter { !privateIDs.contains($0.listId ?? "") }
        let recent = history.visible(in: publicTasks)
        VStack(spacing: 0) {
            if model.selecting {
                SelectionHeader(items: results).padding(.horizontal, 20)
            } else {
                searchBar(results)
                filters(tasks)
            }
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 18) {
                    if results.isEmpty {
                        ContentUnavailableView {
                            Label("No results", systemImage: "magnifyingglass")
                        } description: {
                            Text("Check the spelling or change your filters.")
                        } actions: {
                            if hasFilters {
                                Button("Clear filters") { clearFilters() }
                            }
                        }
                    } else {
                        HStack {
                            Text(summary(results.count, byList.count))
                                .font(.bodyText(14)).foregroundStyle(Color.muted)
                            Spacer()
                            if !model.selecting {
                                Button("Select") {
                                    focused = false
                                    model.selecting = true
                                }.frame(minHeight: 44)
                            }
                        }
                        if let inbox = byList[Self.inbox] {
                            group("Inbox", color: .muted, items: inbox)
                        }
                        ForEach(folders) { list in
                            if let items = byList[list.id] {
                                group(list.name, color: .folder(list.color), items: items)
                            }
                        }
                    }
                    if !model.selecting {
                        if !model.state.unlocked && !privateIDs.isEmpty {
                            privateRow(privateIDs.count)
                        }
                        historyRows(recent)
                    }
                }
                .padding(.horizontal, 20)
                .padding(.bottom, 20)
            }
            .scrollDismissesKeyboard(.interactively)
        }
        .background(Color.paper)
        .sheet(isPresented: $choosingDates) {
            SearchRangePicker(range: $range, now: model.now, firstWeekday: model.state.settings.firstWeekday)
                .presentationDetents([.medium, .large])
                .presentationBackground(Color.paper)
                .privacyShield(phase)
        }
        // The field must really own the keyboard when Search opens: the first keystrokes go to it.
        .onAppear {
            guard !autoFocused else { return }
            autoFocused = true
            if !model.selecting { focused = true }
        }
        .task {
            // Fallback only: if the push transition dropped the request above, ask again once it has landed.
            try? await Task.sleep(for: .milliseconds(400))
            if !retriedFocus && !model.selecting && !focused && !choosingDates && query.isEmpty { focused = true }
            retriedFocus = true
        }
        .onChange(of: model.selecting) { if model.selecting { focused = false } }
        .onChange(of: results.map(\.id)) { _, ids in
            guard model.selecting else { return }
            model.selected.formIntersection(ids)
            if ids.isEmpty { model.deselect() }
        }
        .onChange(of: model.path) { old, new in
            if old.last == .search, new.count > old.count, phase == .active {
                remember(results)
            }
        }
    }

    private func summary(_ count: Int, _ groups: Int) -> String {
        let result = count == 1 ? String(localized: "1 result") : String(localized: "\(count) results")
        return groups == 1 ? String(localized: "\(result) in 1 list") :
            String(localized: "\(result) in \(groups) lists")
    }

    private func searchBar(_ results: [Item]) -> some View {
        HStack(spacing: 16) {
            HStack(spacing: 10) {
                Image(systemName: "magnifyingglass").foregroundStyle(Color.muted)
                TextField("Search tasks and notes", text: $query)
                    .focused($focused).submitLabel(.search).autocorrectionDisabled()
                    .textInputAutocapitalization(.never)
                    .onSubmit { remember(results) }
                    .accessibilityIdentifier("TaskSearch")
                if !query.isEmpty {
                    Button {
                        query = ""
                        focused = true
                    } label: {
                        Image(systemName: "xmark.circle.fill")
                            .font(.system(size: 22)).foregroundStyle(Color.muted.opacity(0.75))
                            .frame(width: 44, height: 44)
                    }.accessibilityLabel("Clear search")
                }
            }
            .padding(.leading, 16)
            .frame(minHeight: 44)
            .background(Color.tray, in: Capsule())
            .overlay(Capsule().strokeBorder(focused ? Color.blueInk : Color.line, lineWidth: 1).allowsHitTesting(false))
            Button("Cancel") { dismiss() }.frame(minHeight: 44)
        }
        .padding(.horizontal, 20).padding(.bottom, 12)
    }

    private func filters(_ tasks: [Item]) -> some View {
        let tags = Set(tasks.flatMap(\.tags)).sorted { $0.localizedStandardCompare($1) == .orderedAscending }
        return ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                filter("Status", value: $status, choices: ["Open", "Done", "Blocked", "Ready", "Overdue", "Unplanned"].map { ($0, $0) })
                filter("List", value: $folder, choices: [(Self.inbox, "Inbox")] + folders.map { ($0.id, $0.name) })
                filter("Tag", value: $tag, choices: tags.map { ($0, $0) })
                Button {
                    focused = false
                    choosingDates = true
                } label: {
                    let date = range.map { interval in
                        let format = Date.FormatStyle.dateTime.day().month(.abbreviated)
                        return interval.lowerBound.formatted(format) + " – " + interval.upperBound.formatted(format)
                    }
                    filterLabel(date ?? "Date", active: range != nil)
                }
                filter("Priority", value: $priority,
                       choices: ["none", "low", "medium", "high"].map { ($0, $0.capitalized) })
                if hasFilters { Button("Clear filters") { clearFilters() }.frame(minHeight: 44) }
            }.padding(.horizontal, 20)
        }
    }

    @ViewBuilder private func filter(_ label: String, value: Binding<String>, choices: [(String, String)]) -> some View {
        let selected = choices.first { $0.0 == value.wrappedValue }?.1
        if let selected {
            Button { value.wrappedValue = "" } label: {
                filterLabel("\(label): \(selected)", active: true, symbol: "xmark")
            }
            .accessibilityLabel("Clear \(label) filter, \(selected)")
        } else {
            Menu {
                Picker(label, selection: value) {
                    Text("Any").tag("")
                    ForEach(choices, id: \.0) { key, text in Text(text).tag(key) }
                }
            } label: {
                filterLabel(label, active: false)
            }
            .disabled(choices.isEmpty)
        }
    }

    private func filterLabel(_ label: String, active: Bool, symbol: String = "chevron.down") -> some View {
        HStack(spacing: 8) {
            Text(label)
            Image(systemName: symbol).font(.system(size: 10, weight: .semibold))
        }
        .font(.bodyText(13, bold: true))
        .foregroundStyle(active ? Color.blueInk : Color.ink)
        .padding(.horizontal, 14).padding(.vertical, 9)
        .background(active ? Color.wash : Color.sheet, in: Capsule())
        .overlay(Capsule().strokeBorder(active ? Color.blueInk : Color.line, lineWidth: 0.7))
        .frame(minHeight: 44).contentShape(Rectangle())
    }

    private func group(_ name: String, color: Color, items: [Item]) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                RoundedRectangle(cornerRadius: 2).fill(color).frame(width: 10, height: 10)
                Text(name).sectionLabel()
            }.padding(.leading, 2)
            if items.count > 40 {
                LazyVStack(spacing: 0) {
                    ForEach(items) { item in
                        if item.id != items.first?.id { Divider() }
                        TaskLine(item: item, query: term)
                    }
                }.surface()
            } else {
                TaskGroup(items: items, query: term)
            }
        }
    }

    private func privateRow(_ count: Int) -> some View {
        HStack {
            Image(systemName: "lock")
            Text(count == 1 ? "1 private list hidden" : "\(count) private lists hidden")
            Spacer()
            Button("Unlock") { Task { await model.unlock() } }
                .foregroundStyle(Color.blueInk).frame(minHeight: 44)
        }
        .font(.bodyText(14)).foregroundStyle(Color.muted)
        .padding(.vertical, 6)
        .overlay(alignment: .top) { Divider() }
    }

    private func historyRows(_ recent: [String]) -> some View {
        DisclosureGroup("Recent searches", isExpanded: $showHistory) {
            if recent.isEmpty { Text("No recent searches").foregroundStyle(Color.muted) }
            ForEach(recent, id: \.self) { text in
                Button {
                    query = text
                    clearFilters()
                    showHistory = false
                } label: {
                    Label(text, systemImage: "clock.arrow.circlepath")
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                }
            }
            if !recent.isEmpty { Button("Clear recent searches") { history.clear() }.frame(minHeight: 44) }
        }
        .font(.bodyText(15)).padding(.vertical, 12)
        .overlay(alignment: .top) { Divider() }
    }

    private func remember(_ results: [Item]) {
        guard !term.isEmpty, !model.state.unlocked, let match = results.first,
              model.state.folder(match.listId)?.isPrivate != true else { return }
        history.save(term, matching: match)
    }

    private func clearFilters() {
        status = ""
        priority = ""
        folder = ""
        tag = ""
        range = nil
    }
}

private struct SearchRangePicker: View {
    @Environment(\.dismiss) private var dismiss
    @Binding var range: ClosedRange<Date>?
    @State private var from: Date
    @State private var through: Date
    private var calendar: Calendar

    init(range: Binding<ClosedRange<Date>?>, now: Date, firstWeekday: Int) {
        _range = range
        _from = State(initialValue: range.wrappedValue?.lowerBound ?? now)
        _through = State(initialValue: range.wrappedValue?.upperBound ?? now)
        calendar = .autoupdatingCurrent
        if firstWeekday > 0 { calendar.firstWeekday = firstWeekday }
    }

    var body: some View {
        VStack(spacing: 20) {
            HStack {
                Button("Cancel") { dismiss() }
                Spacer()
                Text("Dates").font(.head(20))
                Spacer()
                Button("Apply") {
                    range = calendar.startOfDay(for: from)...calendar.startOfDay(for: through)
                    dismiss()
                }
            }
            DatePicker("From", selection: $from, displayedComponents: .date)
                .onChange(of: from) { if through < from { through = from } }
            DatePicker("Through", selection: $through, in: from..., displayedComponents: .date)
            Text("Shows tasks with a deadline or a work block in this range.")
                .font(.bodyText(14)).foregroundStyle(Color.muted).frame(maxWidth: .infinity, alignment: .leading)
            Button("Clear date filter") {
                range = nil
                dismiss()
            }.frame(minHeight: 44)
        }
        .padding(20)
        .environment(\.calendar, calendar)
        .tint(Color.blueInk)
    }
}
