import SwiftUI

struct PreferencesScreen: View {
    @Environment(Planner.self) private var model
    @Environment(\.dynamicTypeSize) private var typeSize
    private var options: DisplayOptions { model.state.settings }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                PageHeader(back: "Today", title: "Settings")
                group("Assistant") {
                    Button { model.path.append(.pro) } label: {
                        row("Daylight Pro", model.pro.available ? "Preview active" : "")
                    }
                    .accessibilityIdentifier("OpenDaylightPro")
                    if model.pro.available { assistantRows }
                }
                group("Notifications") { NotificationSummary() }
                group("Appearance") {
                    menu("Appearance", "appearance", options.appearance,
                         [("system", "System"), ("light", "Light"), ("dark", "Dark")])
                }
                group("Calendar") {
                    menu("First day of week", "firstWeekday", options.firstWeekday,
                         [(0, "System")] + Calendar.autoupdatingCurrent.weekdaySymbols.enumerated().map { ($0 + 1, $1) })
                    Divider()
                    menu("Time format", "timeFormat", options.timeFormat,
                         [("system", "System"), ("12", "12-hour"), ("24", "24-hour")])
                }
                group("Planning") {
                    Button { model.path.append(.capacity) } label: { row("Daily capacity", "") }
                    Divider()
                    Button { model.path.append(.memory) } label: { row("Memory", options.pauseLearning ? "Paused" : "") }
                }
                group("Privacy") {
                    menu("Private lock delay", "lockDelay", options.lockDelay,
                         [(0, "Immediately"), (60, "1 minute"), (300, "5 minutes")])
                }
                group("Health") {
                    Button { model.path.append(.healthAccess) } label: { row("Apple Health", "") }
                }
                group("Data") {
                    Button { model.path.append(.backup) } label: { row("Export and restore", "") }
                    Divider()
                    Button { model.path.append(.trash) } label: {
                        row("Recently Deleted", trashSummary)
                    }
                }
                group("About") {
                    row("Works offline · no account", "", arrow: false)
                    Divider()
                    row("Version", version, arrow: false)
                }
            }
            .padding(.horizontal, 20)
            .padding(.bottom, 32)
        }
        .foregroundStyle(Color.ink)
        .background(Color.paper)
        .task(id: model.pro.available) { if model.pro.available { await model.assistant.refresh() } }
    }

    private var version: String {
        let info = Bundle.main.infoDictionary
        let version = info?["CFBundleShortVersionString"] as? String ?? "1.0"
        let build = info?["CFBundleVersion"] as? String ?? "1"
        return "\(version) (\(build))"
    }

    private var trashSummary: String {
        let count = model.state.lists.filter { $0.deletedAt != nil }.count +
            model.state.tasks.filter(\.trashRoot).count
        let countWithTrackers = count + model.state.tracking.trackers.filter { $0.deletedAt != nil }.count +
            model.state.tracking.entries.filter { $0.deletedAt != nil && model.state.tracking.item($0.trackerId)?.deletedAt == nil }.count
        return countWithTrackers == 1 ? String(localized: "1 item · kept 30 days") :
            String(localized: "\(countWithTrackers) items · kept 30 days")
    }

    @ViewBuilder
    private func group<Content: View>(_ title: LocalizedStringKey, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title).font(.bodyText(12, bold: true)).tracking(0.5)
                .textCase(.uppercase).foregroundStyle(Color.muted).padding(.leading, 4)
                .accessibilityAddTraits(.isHeader)
            VStack(spacing: 0) { content() }
                .background(Color.sheet, in: RoundedRectangle(cornerRadius: 12))
                .overlay(RoundedRectangle(cornerRadius: 12).strokeBorder(Color.line, lineWidth: 0.5).allowsHitTesting(false))
        }
    }

    private func menu<Value: Hashable>(
        _ title: LocalizedStringKey, _ field: String, _ current: Value, _ choices: [(Value, String)]
    ) -> some View {
        Menu {
            Picker(title, selection: Binding(get: { current }, set: { value in
                model.send("settings", [field: value])
            })) {
                ForEach(choices, id: \.0) { value, label in
                    Text(label).tag(value)
                }
            }
        } label: {
            row(title, choices.first(where: { $0.0 == current })?.1 ?? "")
        }
    }

    private func row(_ label: LocalizedStringKey, _ value: String, arrow: Bool = true) -> some View {
        let name = Text(label).font(.bodyText(16)).multilineTextAlignment(.leading).foregroundStyle(Color.ink)
        let detail = Text(value).font(.bodyText(15)).foregroundStyle(Color.muted)
        return HStack(spacing: 8) {
            // Label and value side by side while both fit whole words; otherwise the value goes under the label
            // (large text sizes), so neither breaks inside a word.
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) {
                    name.fixedSize()
                    Spacer(minLength: 0)
                    detail.multilineTextAlignment(.trailing).fixedSize()
                }
                VStack(alignment: .leading, spacing: 2) {
                    name
                    if !value.isEmpty { detail.multilineTextAlignment(.leading) }
                }.frame(maxWidth: .infinity, alignment: .leading)
            }
            if arrow {
                Image(systemName: "chevron.right").font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(Color.muted).accessibilityHidden(true)
            }
        }
        .padding(.horizontal, 16).padding(.vertical, 10)
        .frame(minHeight: 48).contentShape(Rectangle())
    }
}

/// "Use Daylight server", inside Settings › Assistant. The model is picked in the assistant window.
extension PreferencesScreen {
    @ViewBuilder fileprivate var assistantRows: some View {
        let host = model.assistant
        Divider()
        if host.configured {
            let consent = Binding(get: { host.consent }, set: { host.setConsent($0) })
            let text = VStack(alignment: .leading, spacing: 3) {
                Text("Use Daylight server").font(.bodyText(16)).foregroundStyle(Color.ink)
                Text("Sends your request and the public tasks it needs. Private items stay on this device.")
                    .font(.bodyText(13)).foregroundStyle(Color.muted)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Group {
                if typeSize.isAccessibilitySize {
                    // The switch under its text, so the explanation keeps the full width.
                    VStack(alignment: .leading, spacing: 8) {
                        text
                        Toggle("Use Daylight server", isOn: consent).labelsHidden()
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                } else {
                    Toggle(isOn: consent) { text }
                }
            }
            .tint(Color.action)
            .padding(.horizontal, 16).padding(.vertical, 10).frame(minHeight: 48)
            .accessibilityIdentifier("UseDaylightServerToggle")
        } else {
            VStack(alignment: .leading, spacing: 3) {
                Text("Assistant server not configured").font(.bodyText(16)).foregroundStyle(Color.ink)
                Text("Requests are handled on this device.").font(.bodyText(13)).foregroundStyle(Color.muted)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 16).padding(.vertical, 10).frame(minHeight: 48)
            .accessibilityElement(children: .combine)
        }
    }
}

private struct DeletedRecord: Identifiable {
    let id: String
    let name: String
    let isList: Bool
    let locked: Bool
    let count: Int
    let deleted: Date
    var trackerKind: String?

    var icon: String {
        if locked { return "lock" }
        if isList { return "list.bullet" }
        switch trackerKind {
        case "Tracker": return "chart.line.uptrend.xyaxis"
        case "Entry": return "square.and.pencil"
        default: return "checkmark.circle"
        }
    }

    func daysLeft(now: Date) -> Int {
        max(0, min(30, Int(ceil(30 - now.timeIntervalSince(deleted) / 86_400))))
    }

    var subtitle: String {
        let date = deleted.formatted(.dateTime.day().month(.abbreviated))
        if let trackerKind { return trackerKind + " · " + date }
        if isList {
            return count == 1 ? String(localized: "List · 1 task · deleted \(date)") :
                String(localized: "List · \(count) tasks · deleted \(date)")
        }
        if count == 0 { return String(localized: "Task · deleted \(date)") }
        return count == 1 ? String(localized: "Task · 1 step · deleted \(date)") :
            String(localized: "Task · \(count) steps · deleted \(date)")
    }
}

struct TrashScreen: View {
    @Environment(Planner.self) private var model
    @State private var selecting = false
    @State private var selection = Set<String>()
    @State private var pendingDelete = [String]()
    @State private var deleteEverything = false
    @State private var confirmDelete = false

    private var records: [DeletedRecord] {
        let state = model.state
        let tasks = state.tasks.filter { $0.deletedAt != nil }
        let listCounts = Dictionary(grouping: tasks, by: \.listId).mapValues(\.count)
        let stepCounts = Dictionary(grouping: tasks, by: \.parentId).mapValues(\.count)
        let lists = state.lists.compactMap { folder -> DeletedRecord? in
            guard let at = folder.deletedAt else { return nil }
            return DeletedRecord(id: folder.id, name: folder.name, isList: true,
                                 locked: folder.isPrivate && !state.unlocked, count: listCounts[folder.id] ?? 0,
                                 deleted: Date(timeIntervalSince1970: Double(at) / 1000))
        }
        let items = tasks.compactMap { task -> DeletedRecord? in
            guard task.trashRoot, let at = task.deletedAt else { return nil }
            return DeletedRecord(id: task.id, name: task.title, isList: false,
                                 locked: state.folder(task.listId)?.isPrivate == true && !state.unlocked,
                                 count: stepCounts[task.id] ?? 0, deleted: Date(timeIntervalSince1970: Double(at) / 1000))
        }
        let trackers = state.tracking.trackers.compactMap { t -> DeletedRecord? in
            guard let at = t.deletedAt else { return nil }
            return DeletedRecord(id:t.id,name:t.name,isList:false,locked:t.locked,count:0,deleted:Date(timeIntervalSince1970:Double(at)/1000),trackerKind:"Tracker")
        }
        let logs = state.tracking.entries.compactMap { e -> DeletedRecord? in
            guard let at = e.deletedAt, let t = state.tracking.item(e.trackerId),t.deletedAt == nil else { return nil }
            return DeletedRecord(id:e.id,name:t.name + " · " + t.summary(e.values,state.settings.timeFormat),isList:false,locked:t.locked,count:0,deleted:Date(timeIntervalSince1970:Double(at)/1000),trackerKind:"Entry")
        }
        return (lists + items + trackers + logs).sorted { $0.deleted > $1.deleted }
    }

    var body: some View {
        let entries = records
        VStack(spacing: 0) {
            PageHeader(back: model.backTitle, title: "Recently Deleted")
                .overlay(alignment: .topTrailing) {
                    if !entries.isEmpty {
                        Button(selecting ? "Done" : "Select") {
                            selection.removeAll()
                            selecting.toggle()
                        }
                        .font(.bodyText(16)).foregroundStyle(Color.blueInk).frame(minHeight: 44)
                    }
                }
                .padding(.horizontal, 20)
            if entries.isEmpty {
                ContentUnavailableView("Nothing in Recently Deleted", systemImage: "trash",
                    description: Text("Deleted items stay here for 30 days."))
            } else {
                trashList(entries)
                footer(entries)
            }
        }
        .background(Color.paper)
        .foregroundStyle(Color.ink)
        .onChange(of: entries.map(\.id)) { _, ids in
            selection.formIntersection(ids)
            if ids.isEmpty { selecting = false }
        }
        .confirmationDialog("This can’t be undone.", isPresented: $confirmDelete, titleVisibility: .visible) {
            Button(deleteEverything ? "Delete all" : "Delete now", role: .destructive) {
                if deleteEverything {
                    if model.send("deleteAll", ["confirmed": true]) { clearSelection() }
                } else {
                    perform("deleteNow", ids: pendingDelete)
                }
            }
            Button("Cancel", role: .cancel) {}
        }
    }

    private func trashList(_ entries: [DeletedRecord]) -> some View {
        List {
            Section {
                ForEach(entries) { entry in
                    actions(entry)
                        .listRowBackground(Color.sheet)
                        .listRowInsets(EdgeInsets(top: 0, leading: 16, bottom: 0, trailing: 16))
                        .listRowSeparatorTint(Color.line)
                }
            } header: {
                VStack(alignment: .leading, spacing: 28) {
                    Label("Items are removed after 30 days. Tap an item, or swipe it left, to restore or delete it now.", systemImage: "clock")
                        .font(.bodyText(14))
                    Text(entries.count == 1 ? "1 ITEM" : "\(entries.count) ITEMS")
                        .font(.bodyText(12, bold: true)).tracking(0.5)
                }
                .foregroundStyle(Color.muted)
                .textCase(nil)
                .listRowInsets(EdgeInsets(top: 8, leading: 4, bottom: 12, trailing: 4))
            } footer: {
                Text("Swipe left on any item for Restore or Delete now.")
                    .font(.bodyText(14)).foregroundStyle(Color.muted)
                    .listRowInsets(EdgeInsets(top: 12, leading: 4, bottom: 0, trailing: 4))
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
        .contentMargins(.top, 0, for: .scrollContent)
        .contentMargins(.horizontal, 20, for: .scrollContent)
    }

    @ViewBuilder private func actions(_ entry: DeletedRecord) -> some View {
        if entry.locked {
            Button { Task { await model.unlock() } } label: { row(entry) }
                .buttonStyle(.plain)
        } else if selecting {
            Button {
                if !selection.insert(entry.id).inserted { selection.remove(entry.id) }
            } label: { row(entry) }
                .buttonStyle(.plain)
                .accessibilityAddTraits(selection.contains(entry.id) ? .isSelected : [])
        } else {
            Menu {
                Button("Restore", systemImage: "arrow.uturn.backward") { perform("restore", ids: [entry.id]) }
                Button("Delete now", systemImage: "trash", role: .destructive) { confirm([entry.id]) }
            } label: { row(entry) }
            .buttonStyle(.plain)
            .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                Button { confirm([entry.id]) } label: { Label("Delete now", systemImage: "trash") }.tint(Color.signal)
                Button { perform("restore", ids: [entry.id]) } label: {
                    Label("Restore", systemImage: "arrow.uturn.backward")
                }.tint(Color.blueInk)
            }
        }
    }

    private func row(_ entry: DeletedRecord) -> some View {
        let left = entry.daysLeft(now: model.now)
        return HStack(spacing: 12) {
            if selecting && !entry.locked {
                Image(systemName: selection.contains(entry.id) ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(Color.blueInk)
            }
            Image(systemName: entry.icon)
                .font(.system(size: 17)).frame(width: 36, height: 36)
                .background(Color.tray, in: RoundedRectangle(cornerRadius: 8))
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 3) {
                Text(entry.locked ? "Private" : entry.name).font(.bodyText(16, bold: true)).lineLimit(2)
                if !entry.locked {
                    Text(entry.subtitle).font(.bodyText(13)).foregroundStyle(Color.muted).lineLimit(1)
                }
            }
            Spacer(minLength: 0)
            if !entry.locked {
                Text(left == 1 ? "1 day left" : "\(left) days left")
                    .font(.bodyText(13, bold: true)).foregroundStyle(Color.muted)
                    .padding(.horizontal, left <= 3 ? 10 : 0).padding(.vertical, 4)
                    .background(left <= 3 ? Color.tray : Color.clear, in: Capsule())
            }
        }
        .multilineTextAlignment(.leading)
        .padding(.vertical, 10)
        .frame(minHeight: 66)
        .foregroundStyle(Color.ink).contentShape(Rectangle())
    }

    private func footer(_ entries: [DeletedRecord]) -> some View {
        VStack(spacing: 4) {
            if selecting {
                HStack {
                    Button("Restore") {
                        perform("restore", ids: entries.map(\.id).filter(selection.contains))
                    }.foregroundStyle(Color.blueInk)
                    Spacer()
                    Button("Delete now") { confirm(entries.map(\.id).filter(selection.contains)) }
                        .foregroundStyle(Color.signal)
                }.disabled(selection.isEmpty)
            } else {
                Button("Delete all") {
                    if entries.contains(where: \.locked) {
                        Task { if await model.unlock() { confirm([], all: true) } }
                    } else {
                        confirm([], all: true)
                    }
                }.foregroundStyle(Color.signal)
            }
            Text("This can’t be undone.").font(.bodyText(13)).foregroundStyle(Color.muted)
        }
        .font(.bodyText(16, bold: true))
        .buttonStyle(.borderless)
        .padding(.horizontal, 24)
        .padding(.vertical, 12)
    }

    private func clearSelection() {
        selection.removeAll()
        selecting = false
    }

    private func confirm(_ ids: [String], all: Bool = false) {
        pendingDelete = ids
        deleteEverything = all
        confirmDelete = true
    }

    private func perform(_ command: String, ids: [String]) {
        guard let first = ids.first else { return }
        var fields: [String: Any] = ["id": first]
        if ids.count > 1 { fields["moreIds"] = Array(ids.dropFirst()) }
        if command == "deleteNow" { fields["confirmed"] = true }
        if model.send(command, fields, toast: command == "restore" ? "Restored" : nil) {
            clearSelection()
        }
    }
}
