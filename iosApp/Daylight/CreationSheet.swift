import SwiftUI

/// New task: one sheet that shows all fields or fewer, over one draft that holds them either way.
struct CaptureSheet: View {
    @Environment(Planner.self) var model
    let list, parent: String?
    let mic: Bool
    var body: some View { CreationForm(form: model.creation(list: list, parent: parent), mic: mic) }
}

private struct CreationForm: View {
    @Environment(Planner.self) var model
    @Environment(\.dismiss) var dismiss
    @Environment(\.scenePhase) private var phase
    @Environment(\.dynamicTypeSize) private var textSize
    @Bindable var form: Creation
    let mic: Bool
    @FocusState private var focus: CreationFocus?
    @State private var resume = false
    @State private var closing = false
    @State private var returned = false
    /// The row that is open, among the first fields or the chips.
    @State private var open: String?
    @State private var height: CGFloat = 1000
    /// How many tasks Add another saved while this sheet was open.
    @State private var count = 0
    /// Little height is left above the keyboard, as in landscape. The buttons then move up beside Cancel, so the title stays in sight.
    private var short: Bool { height < 330 }

    var body: some View {
        VStack(spacing: 0) {
            header
            ScrollViewReader { page in
                ScrollView {
                    VStack(alignment: .leading, spacing: 12) {
                        title.id("title")
                        if short { added }
                        CreationSuggestions(form: form)
                        if form.allFields { MainFields(form: form, open: $open) } else { FewerFields(form: form, open: $open) }
                        Text("Try “every Tue 7:30am” or “tomorrow 1pm for 20 min”").font(.type(.bodySm)).foregroundStyle(Color.muted)
                        if form.allFields { MoreFields(form: form, focus: $focus) }
                    }.padding(.horizontal, 20).padding(.bottom, 20)
                }.scrollDismissesKeyboard(.interactively)
                .onChange(of: count) { page.scrollTo("title", anchor: .top) }
                .onChange(of: open) { _, row in
                    guard let row else { return }
                    // Priority is one short line. The others need the room the keyboard takes.
                    if row != "Priority" { focus = nil }
                    Task {
                        try? await Task.sleep(for: .milliseconds(350))
                        withAnimation { page.scrollTo(row) }
                    }
                }
            }
            if !short { buttons }
        }.padding(.top, 14)
        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height = $0 }
        .presentationDetents([.large])
        .draft(form.started, isPrivate: form.isPrivate)
        .onAppear { if mic { listen() } else { focus = .title } }
        // End the keyboard transition before the sheet is suspended. The draft is written at once.
        .onChange(of: phase) {
            if phase == .active {
                if resume { focus = .title }
                resume = false
            } else {
                form.keep()
                if focus == .title { resume = true; focus = nil }
            }
        }
        .task(id: form.input) {
            try? await Task.sleep(for: .milliseconds(90))
            if !Task.isCancelled { form.reparse() }
        }
        .task(id: form.task) {
            try? await Task.sleep(for: .milliseconds(form.isPrivate ? 0 : 400))
            if !Task.isCancelled { form.keep() }
        }
        .onDisappear { model.speech.stop() }
        .alert("Discard draft?", isPresented: $closing) {
            Button("Discard", role: .destructive) { form.discard(); dismiss() }
            if form.keeps { Button("Keep for later") { form.keep(); dismiss() } }
            Button("Keep editing", role: .cancel) {}
        } message: { Text(form.parent == nil ? "This task hasn’t been added yet." : "This step hasn’t been added yet.") }
    }

    private var header: some View {
        let name = Text(form.parent == nil ? "New task" : "New step").font(.type(.titleLg)).accessibilityAddTraits(.isHeader)
        return ZStack {
            if !textSize.isAccessibilitySize && !short { name }
            HStack {
                Button("Cancel") { if form.started { closing = true } else { form.keep(); dismiss() } }.link()
                Spacer(minLength: 12)
                Button(form.allFields ? "Fewer fields" : "All fields") { open = nil; form.switchLayout() }.link()
                if short { actions }
            }.font(.type(.labelLg))
        }.padding(.horizontal, 20)
    }

    private var title: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 4) {
                TextField("What do you need to do?", text: Binding(get: { form.task.title }, set: { returned = $0.isReturn(after: form.task.title); form.task.type($0) }),
                          prompt: Text("What do you need to do?").foregroundStyle(Color.muted), axis: .vertical)
                    .lineLimit(1...4).font(.type(.titleLg)).submitLabel(.done)
                    .focused($focus, equals: .title).accessibilityIdentifier("TaskTitle")
                    .onChange(of: form.task.title) { _, new in typed(new) }
                if model.speech.isAvailable {
                    Button { listen() } label: {
                        Image(systemName: model.speech.isListening ? "stop.circle.fill" : "mic").iconFont(18).foregroundStyle(Color.muted).frame(width: 44, height: 44)
                    }.accessibilityLabel(model.speech.isListening ? "Stop dictation" : "Dictate")
                }
            }.frame(minHeight: 48)
            if let message = model.speech.message { Text(message).font(.type(.bodySm)).foregroundStyle(Color.signal) }
            if model.speech.denied { OpenSettingsButton() }
        }
    }
    /// Return adds the task. The field has several lines for a long title, so Return reaches it as a line break.
    private func typed(_ new: String) {
        guard new.contains(where: \.isNewline) else { return }
        form.task.type(returned ? new.filter { !$0.isNewline } : new.oneLine)
        if returned { returned = false; add() }
    }

    private var buttons: some View {
        VStack(spacing: 0) {
            Divider()
            Group {
                if textSize.isAccessibilitySize {
                    VStack(alignment: .trailing, spacing: 0) { added; actions }.frame(maxWidth: .infinity, alignment: .trailing)
                } else {
                    HStack(spacing: 8) { added; Spacer(minLength: 0); actions }
                }
            }.font(.type(.labelLg)).padding(.horizontal, 20).padding(.vertical, 5)
        }.background(Color.paper)
    }
    private var actions: some View {
        HStack(spacing: 8) {
            Button("Add another") { addAnother() }.padding(.horizontal, 10).link().opacity(form.ready ? 1 : 0.4).disabled(!form.ready)
            Button { add() } label: {
                Text("Add").foregroundStyle(.white).padding(.horizontal, 22).frame(minHeight: 40)
                    .background(Color.action.opacity(form.ready ? 1 : 0.4), in: Capsule()).frame(minHeight: 44).contentShape(Rectangle())
            }.disabled(!form.ready)
        }.fixedSize()
    }
    /// What Add another just saved. Its Undo removes that task and leaves the one being typed.
    @ViewBuilder private var added: some View {
        if count > 0, let message = model.message {
            HStack(spacing: 4) {
                Text(message.text).font(.type(.bodySm)).lineLimit(2)
                if message.change != nil { Button("Undo") { Task { await model.undoMessage() } }.padding(.horizontal, 6).frame(minWidth: 44).link() }
            }
        }
    }

    private func add() { if form.save() { dismiss() } }
    private func addAnother() {
        guard form.save(another: true) else { return }
        open = nil
        count += 1
        focus = .title
    }
    private func listen() {
        if model.speech.isListening { model.speech.stop(); return }
        let prefix = form.task.title.clean
        Task { await model.speech.start { text in form.task.type(prefix.isEmpty ? text : prefix + " " + text) } }
    }
}
enum CreationFocus: Hashable { case title, step(String) }

// MARK: Rows

/// One field: its name, what it is set to or a quiet "None", and × to clear it. It opens in place.
private struct FieldRow<Fields: View>: View {
    @Environment(\.dynamicTypeSize) private var textSize
    let title, icon: String
    let value: String?
    var unset = "None"
    /// A group shows an arrow instead of "None", because it is closed until it is needed.
    var group = false
    let open: Bool
    let toggle: () -> Void
    var clear: (() -> Void)?
    @ViewBuilder let fields: Fields
    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 0) {
                Button(action: toggle) {
                    HStack(spacing: 10) {
                        Image(systemName: icon).iconFont(16).foregroundStyle(Color.muted).frame(width: 26)
                        if textSize.isAccessibilitySize {
                            VStack(alignment: .leading, spacing: 2) { name; shown }
                            Spacer(minLength: 0)
                        } else {
                            name
                            Spacer(minLength: 12)
                            shown
                        }
                        if group { Image(systemName: open ? "chevron.up" : "chevron.down").iconFont(13, weight: .semibold).foregroundStyle(Color.muted) }
                    }.padding(.leading, 12).padding(.trailing, clears ? 4 : 14).padding(.vertical, 6)
                        .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading).contentShape(Rectangle())
                }.accessibilityLabel(title)
                    .accessibilityValue([value?.inWords ?? (group ? nil : unset), open ? "Expanded" : "Collapsed"].compactMap(\.self).joined(separator: ", "))
                if clears, let clear {
                    Button(action: clear) { Image(systemName: "xmark").iconFont(13, weight: .semibold).foregroundStyle(Color.muted).frame(width: 44, height: 44) }
                        .accessibilityLabel("Remove \(title.lowercased())")
                }
            }
            if open {
                VStack(alignment: .leading, spacing: 12) { fields }
                    .frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, 14).padding(.bottom, 14)
            }
        }.id(title)
    }
    private var clears: Bool { value != nil && clear != nil }
    private var name: some View { Text(title).font(.type(.bodyLg)).foregroundStyle(Color.ink).multilineTextAlignment(.leading) }
    @ViewBuilder private var shown: some View {
        if let value { Text(value).font(.type(.labelLg)).foregroundStyle(Color.blueInk).lineLimit(group ? 1 : 2).multilineTextAlignment(textSize.isAccessibilitySize ? .leading : .trailing) }
        else if !group { Text(unset).font(.type(.bodySm)).foregroundStyle(Color.muted) }
    }
}
/// Buttons in a row that wraps.
struct Wrap: Layout {
    var spacing: CGFloat = 8
    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let places = arrange(proposal.width ?? .infinity, subviews)
        return CGSize(width: proposal.width ?? places.map(\.maxX).max() ?? 0, height: places.map(\.maxY).max() ?? 0)
    }
    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        for (view, place) in zip(subviews, arrange(bounds.width, subviews)) {
            view.place(at: CGPoint(x: bounds.minX + place.minX, y: bounds.minY + place.minY), proposal: ProposedViewSize(place.size))
        }
    }
    private func arrange(_ width: CGFloat, _ subviews: Subviews) -> [CGRect] {
        var x: CGFloat = 0, y: CGFloat = 0, line: CGFloat = 0
        return subviews.map { view in
            var size = view.sizeThatFits(.unspecified)
            if size.width > width { size = view.sizeThatFits(ProposedViewSize(width: width, height: nil)) }
            if x > 0, x + size.width > width { x = 0; y += line; line = 0 }
            defer { x += size.width + spacing; line = max(line, size.height) }
            return CGRect(origin: CGPoint(x: x, y: y), size: size)
        }
    }
}
private struct Choice: View {
    let label: String
    let on: Bool
    let action: () -> Void
    init(_ label: String, on: Bool, action: @escaping () -> Void) { self.label = label; self.on = on; self.action = action }
    var body: some View {
        Button(action: action) { Text(label).multilineTextAlignment(.leading).chip(active: on).frame(minHeight: 44).contentShape(Rectangle()) }
            .accessibilityLabel(label.inWords).accessibilityAddTraits(on ? .isSelected : [])
    }
}
private extension View {
    /// A button that is only words.
    func link() -> some View { frame(minHeight: 44).contentShape(Rectangle()).foregroundStyle(Color.blueInk) }
}
private func amount(_ n: Int, _ one: String) -> String { n == 1 ? "1 \(one)" : "\(n) \(one)s" }

// MARK: The first fields

/// The fields people set most, labelled from the start. The first four stay above the keyboard.
struct MainFields: View {
    @Environment(Planner.self) var model
    let form: Creation
    @Binding var open: String?
    var body: some View {
        let read = form.reading
        VStack(spacing: 0) {
            if form.parent == nil && form.scene == nil {
                FieldRow(title: "List", icon: "tray", value: form.task.listId.map { model.state.folder($0)?.name ?? "Private" }, unset: "Inbox", open: open == "List", toggle: { toggle("List") }) {
                    ListChoice(form: form) { open = nil }
                }
                Divider()
            }
            DateRows(form: form, read: read, open: $open)
            Divider()
            FieldRow(title: "Priority", icon: "cellularbars", value: form.task.priority == "none" ? nil : form.task.priority.capitalized,
                     open: open == "Priority", toggle: { toggle("Priority") }) { PriorityChoice(form: form) { open = nil } }
            Divider()
            FieldRow(title: "Remind me", icon: "bell", value: model.reminderValue(read, form.scene), open: open == "Remind me", toggle: { toggle("Remind me") },
                     clear: read.alerts?.isEmpty == false ? { form.task.alerts = [] } : nil) { ReminderChoice(form: form, read: read) }
            Divider()
            FieldRow(title: "Repeat", icon: "repeat", value: read.rule.map(model.label), open: open == "Repeat", toggle: { toggle("Repeat") },
                     clear: { form.task.setRule(nil); open = nil }) { RepeatChoice(form: form, read: read) }
        }.surface()
    }
    private func toggle(_ row: String) { open = open == row ? nil : row }
}
/// The two dates. Setting or clearing one never touches the other.
private struct DateRows: View {
    @Environment(Planner.self) var model
    let form: Creation
    let read: Reading
    @Binding var open: String?
    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            FieldRow(title: "Deadline", icon: "flag", value: read.due.map { model.label($0, form.scene?.days) }, open: open == "Deadline" && read.due != nil, toggle: {
                if read.due == nil { form.task.setDue(Dates.due(model.now, timed: false)); open = "Deadline" }
                else { open = open == "Deadline" ? nil : "Deadline" }
            }, clear: { form.task.setDue(nil); if open == "Deadline" { open = nil } }) {
                DeadlineFields(due: Binding(get: { form.reading.due }, set: { form.task.setDue($0) }))
            }
            if !form.task.asWork { swap }
            Divider()
            FieldRow(title: "Work on it", icon: "clock", value: read.work.map { model.label($0, form.scene?.days) }, open: open == "Work on it" && read.work != nil, toggle: {
                if read.work == nil { form.task.setWork(model.suggestWork(before: read.due)); open = "Work on it" }
                else { open = open == "Work on it" ? nil : "Work on it" }
            }, clear: { form.task.setWork(nil); if open == "Work on it" { open = nil } }) {
                if let work = read.work { BlockFields(block: Binding(get: { form.reading.work ?? work }, set: { form.task.setWork($0) })) }
            }
            if let work = read.work, read.due.map({ work.end > $0.closes }) == true { LateWork(block: work, due: read.due, days: form.scene?.days).padding(.leading, 48).padding(.bottom, 10) }
            if form.task.asWork { swap }
        }
    }
    /// A typed "Friday" is a deadline. One tap makes it the day to work on it, and another turns it back.
    @ViewBuilder private var swap: some View {
        if let day = read.day?.planDate?.label("EEE") {
            Button(form.task.asWork ? "Deadline \(day) instead" : "Work on \(day) instead") { form.task.asWork.toggle() }
                .font(.type(.labelLg)).link().padding(.leading, 48).padding(.top, -10)
        }
    }
}
private struct ListChoice: View {
    @Environment(Planner.self) var model
    let form: Creation
    let close: () -> Void
    @State private var naming = false
    var body: some View {
        VStack(spacing: 0) {
            row("Inbox", "tray", nil)
            ForEach(model.state.folders.filter { !$0.isPrivate || model.state.unlocked }) { row($0.name, $0.isPrivate ? "lock" : "list.bullet", $0.id) }
            Button { naming = true } label: { line("New list", "plus", false) }
        }.sheet(isPresented: $naming) { FolderEditor(id: nil) { form.task.listId = $0; close() } }
    }
    private func row(_ name: String, _ icon: String, _ id: String?) -> some View {
        Button { form.task.listId = id; close() } label: { line(name, icon, form.task.listId == id) }
            .accessibilityAddTraits(form.task.listId == id ? .isSelected : [])
    }
    private func line(_ name: String, _ icon: String, _ on: Bool) -> some View {
        HStack(spacing: 10) {
            Image(systemName: icon).iconFont(15).foregroundStyle(Color.muted).frame(width: 24)
            Text(name).foregroundStyle(icon == "plus" ? Color.blueInk : Color.ink).multilineTextAlignment(.leading)
            Spacer(minLength: 0)
            if on { Image(systemName: "checkmark").foregroundStyle(Color.blueInk) }
        }.frame(minHeight: 44).contentShape(Rectangle())
    }
}
private struct PriorityChoice: View {
    let form: Creation
    let close: () -> Void
    var body: some View {
        PriorityPicker(value: Binding(get: { form.task.priority }, set: { form.task.priority = $0; close() })).pickerStyle(.segmented).labelsHidden()
    }
}
private struct RepeatChoice: View {
    @Environment(Planner.self) var model
    let form: Creation
    let read: Reading
    @State private var editing = false
    var body: some View {
        Picker("Repeat", selection: Binding(get: { read.rule?.frequency ?? "" }, set: { choose($0) })) {
            Text("None").tag("")
            ForEach(RepeatRule.frequencies, id: \.self) { Text($0.capitalized).tag($0) }
        }.pickerStyle(.segmented).labelsHidden()
        if let rule = read.rule {
            RepeatDays(rule: Binding(get: { form.reading.rule ?? rule }, set: { form.task.setRule($0) }))
            Button("Times, end and more") { editing = true }.link()
                .sheet(isPresented: $editing) {
                    RepeatEditor(title: form.scene?.title ?? read.title, initial: rule, anchor: start, isPrivate: form.isPrivate, pausable: form.scene == nil) { form.task.setRule($0); return true }
                }
        }
    }
    private var start: Date { read.work?.start.localDate ?? read.due?.localDate ?? model.now }
    private func choose(_ frequency: String) {
        form.task.setRule(frequency.isEmpty ? nil : (read.rule ?? RepeatRule(startDate: Dates.day(start))).every(frequency, model.calendar))
    }
}

// MARK: Reminders

private extension Planner {
    /// "10 min before deadline", "2 reminders", "Usual", or nil when none will come.
    func reminderValue(_ read: Reading, _ scene: StepScene? = nil) -> String? {
        // A template says exactly which reminders its steps get.
        let usual = scene == nil && !read.usual(state.settings.alertDefaults).isEmpty
        if let days = scene?.days, read.alerts?.count == 1, let at = read.alerts?[0].epochMillis {
            return name(Dates.due(Date(timeIntervalSince1970: Double(at) / 1000), timed: true), days)
        }
        guard let alerts = read.alerts, !alerts.isEmpty else { return usual ? "Usual" : nil }
        return (alerts.count == 1 ? alerts[0].label(state.settings.timeFormat) : amount(alerts.count, "reminder")) + (usual ? " + usual" : "")
    }
}
/// Reminders relative to the dates that are set, and at any date and time. Several can be on.
private struct ReminderChoice: View {
    @Environment(Planner.self) var model
    let form: Creation
    let read: Reading
    private var chosen: [TaskReminder] { read.alerts ?? [] }
    var body: some View {
        Wrap {
            if form.scene == nil { Choice("Usual", on: read.alerts == nil) { form.task.alerts = .none } }
            Choice("None", on: read.alerts?.isEmpty == true) { form.task.alerts = [] }
        }
        let usual = form.scene == nil ? read.usual(model.state.settings.alertDefaults) : []
        if !chosen.isEmpty && !usual.isEmpty {
            Text("The \(usual.joined(separator: " and the ")) \(usual.count == 1 ? "keeps its" : "keep their") usual reminder.")
                .font(.type(.bodySm)).foregroundStyle(Color.muted)
        }
        if let work = read.work { before("Work", "block", work.time != nil) }
        if let due = read.due { before("Deadline", "deadline", due.time != nil) }
        if read.work == nil, read.due == nil, let rule = read.rule { before("Each repeat", "occurrence", !rule.times.isEmpty) }
        ForEach(Array(chosen.enumerated()), id: \.offset) { index, alert in
            if alert.anchor == "none" { moment(index, alert) } else if !offered(alert) { other(index, alert) }
        }
        Button { add() } label: { Label("Date and time", systemImage: "plus").link() }
    }
    private func options(_ anchor: String, _ timed: Bool) -> [(String, TaskReminder)] {
        if !timed {
            let nine = "9:00".reminderTime(model.state.settings.timeFormat)
            return [("On the day · " + nine, TaskReminder(anchor: anchor, time: "09:00")), ("1 day before · " + nine, TaskReminder(anchor: anchor, daysBefore: 1, time: "09:00"))]
        }
        return [("At the time", 0), ("10 min before", 10), ("30 min before", 30), ("1 hour before", 60)]
            .map { ($0.0, TaskReminder(anchor: anchor, offsetMin: -$0.1)) } + [("1 day before", TaskReminder(anchor: anchor, daysBefore: 1))]
    }
    private func offered(_ alert: TaskReminder) -> Bool {
        let timed = alert.anchor == "block" ? read.work?.time != nil : alert.anchor == "deadline" ? read.due?.time != nil : read.rule?.times.isEmpty == false
        return options(alert.anchor, timed).contains { $0.1 == alert }
    }
    @ViewBuilder private func before(_ title: String, _ anchor: String, _ timed: Bool) -> some View {
        Text(title).sectionLabel()
        Wrap {
            ForEach(options(anchor, timed), id: \.0) { label, alert in
                let on = chosen.contains(alert)
                Choice(label, on: on) { form.task.alerts = on ? chosen.filter { $0 != alert } : chosen + [alert] }
            }
        }
    }
    /// A typed reminder that is not one of the choices above.
    private func other(_ index: Int, _ alert: TaskReminder) -> some View {
        HStack { Text(alert.label(model.state.settings.timeFormat)); Spacer(minLength: 0); remove(index) }.frame(minHeight: 44)
    }
    /// A reminder of its own, tied to neither date.
    private func moment(_ index: Int, _ alert: TaskReminder) -> some View {
        HStack {
            DatePicker("Reminder", selection: Binding(get: { Date(timeIntervalSince1970: Double(alert.epochMillis ?? 0) / 1000) }, set: { date in
                var next = chosen
                guard next.indices.contains(index) else { return }
                next[index] = Self.at(date)
                form.task.alerts = next
            }), in: model.now...).labelsHidden().clockFormat(model.state.settings.timeFormat)
            Spacer(minLength: 0)
            remove(index)
        }
    }
    private func remove(_ index: Int) -> some View {
        Button { form.task.alerts = chosen.enumerated().filter { $0.offset != index }.map(\.element) } label: {
            Image(systemName: "xmark").iconFont(13, weight: .semibold).foregroundStyle(Color.muted).frame(width: 44, height: 44)
        }.accessibilityLabel("Remove reminder")
    }
    private static func at(_ date: Date) -> TaskReminder {
        TaskReminder(epochMillis: Int64(date.timeIntervalSince1970 * 1000), zone: TimeZone.autoupdatingCurrent.identifier)
    }
    /// Tomorrow at nine, or the day after when that one is taken. It counts at once, so Add never misses it.
    private func add() {
        let days = (1...).lazy.compactMap { Calendar.current.date(bySettingHour: 9, minute: 0, second: 0, of: model.now.daysLater($0)) }
        if let next = days.map(Self.at).first(where: { !chosen.contains($0) }) { form.task.alerts = chosen + [next] }
    }
}

// MARK: Fewer fields

/// The two dates and a chip for each other common field. Anything else that is set is listed, and opens among all fields.
private struct FewerFields: View {
    @Environment(Planner.self) var model
    let form: Creation
    @Binding var open: String?
    var body: some View {
        let task = form.task, read = form.reading
        DateRows(form: form, read: read, open: $open).surface()
        Wrap {
            if form.parent == nil { chip("List", task.listId.map { model.state.folder($0)?.name ?? "Private" }, unset: "Inbox") }
            chip("Priority", task.priority == "none" ? nil : task.priority.capitalized)
            chip("Remind me", read.alerts?.isEmpty == false ? model.reminderValue(read) : nil)
            chip("Repeat", read.rule.map(model.label))
        }
        if let open, !["Deadline", "Work on it"].contains(open) {
            VStack(alignment: .leading, spacing: 12) {
                switch open {
                case "List": ListChoice(form: form) { self.open = nil }
                case "Priority": PriorityChoice(form: form) { self.open = nil }
                case "Remind me": ReminderChoice(form: form, read: read)
                default: RepeatChoice(form: form, read: read)
                }
            }.frame(maxWidth: .infinity, alignment: .leading).padding(14).surface().id(open)
        }
        let more = extras(task)
        if !more.isEmpty {
            VStack(spacing: 0) {
                ForEach(Array(more.enumerated()), id: \.offset) { index, extra in
                    if index > 0 { Divider() }
                    Button {
                        // Looking at one field is not a choice of layout, so the next sheet still opens with fewer.
                        if !form.task.open.contains(extra.group) { form.task.open.append(extra.group) }
                        self.open = nil
                        form.allFields = true
                    } label: {
                        HStack(spacing: 10) {
                            Image(systemName: extra.icon).iconFont(16).foregroundStyle(Color.muted).frame(width: 26)
                            Text(extra.text).foregroundStyle(Color.ink).lineLimit(1)
                            Spacer(minLength: 0)
                            Image(systemName: "chevron.right").iconFont(13, weight: .semibold).foregroundStyle(Color.muted)
                        }.padding(.horizontal, 12).frame(minHeight: 48).contentShape(Rectangle())
                    }.accessibilityLabel(extra.group).accessibilityValue(extra.text)
                }
            }.surface()
        }
    }
    private func chip(_ field: String, _ value: String?, unset: String? = nil) -> some View {
        Button { open = open == field ? nil : field } label: {
            LengthText(value ?? unset ?? field).chip(active: value != nil).frame(minHeight: 44).contentShape(Rectangle())
        }.accessibilityLabel(field).accessibilityValue((value ?? unset ?? "None") + (open == field ? ", Expanded" : ", Collapsed"))
    }
    private func extras(_ task: NewTask) -> [(group: String, icon: String, text: String)] {
        var found = [(group: String, icon: String, text: String)]()
        let steps = task.steps.filter { !$0.title.clean.isEmpty }.count, linked = task.waitsOn.count + task.holdsUp.count
        if !task.notes.clean.isEmpty { found.append(("Description", "text.alignleft", task.notes.clean)) }
        if !task.more.isEmpty { found.append(("Duration and more blocks", "timer", amount(task.more.count, "more time block"))) }
        if steps > 0 { found.append(("Subtasks", "checklist", amount(steps, "subtask"))) }
        if !task.allTags.isEmpty { found.append(("Tags", "tag", task.allTags.map { "#" + $0 }.joined(separator: ", "))) }
        if !task.allLinks.isEmpty { found.append(("Links", "globe", amount(task.allLinks.count, "link"))) }
        if linked > 0 { found.append(("Waits on / Blocks", "link", amount(linked, "linked task"))) }
        if let name = model.trackerName(task) { found.append(("Tracker", "chart.line.uptrend.xyaxis", name)) }
        return found
    }
}
private extension Planner {
    func trackerName(_ task: NewTask) -> String? { task.tracker.flatMap { state.tracking.item($0.trackerId)?.name } }
}

// MARK: Suggestions

/// Past tasks like this one, on one line that scrolls sideways, so the fields stay on screen.
private struct CreationSuggestions: View {
    @Environment(Planner.self) var model
    let form: Creation
    var body: some View {
        if let used = form.task.suggestion {
            HStack {
                Label(used.name, systemImage: "clock.arrow.circlepath").lineLimit(1).foregroundStyle(Color.muted)
                Spacer(minLength: 8)
                Button("Revert suggestion") { form.revertSuggestion() }.link()
            }.font(.type(.labelLg))
        } else if !form.parsed.suggestions.isEmpty {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) { ForEach(form.parsed.suggestions) { chip($0, best: $0.id == form.parsed.suggestions.first?.id) } }.padding(.horizontal, 20).padding(.vertical, 1)
            }.padding(.horizontal, -20)
        }
    }
    private func chip(_ preset: Suggestion, best: Bool) -> some View {
        HStack(spacing: 0) {
            Button { form.use(preset) } label: {
                HStack(spacing: 8) {
                    if let link = preset.trackerLink, let t = model.state.tracking.item(link.trackerId), !t.isPrivate { Image(systemName: t.icon).accessibilityLabel(t.name) }
                    else if best { Image(systemName: "clock.arrow.circlepath").accessibilityHidden(true) }
                    VStack(alignment: .leading, spacing: 1) {
                        Text(preset.name).font(.type(.labelLg))
                        let line = preset.summary(model.state)
                        if !line.isEmpty { LengthText(line).font(.type(.bodySm)).foregroundStyle(Color.muted) }
                    }.lineLimit(1)
                }.padding(.leading, 12).frame(minHeight: 46).contentShape(Rectangle())
            }.accessibilityHint("Fills in the fields")
            Button { form.dismiss(preset) } label: { Image(systemName: "xmark").iconFont(12).foregroundStyle(Color.muted).frame(width: 44, height: 44) }
                .accessibilityLabel("Dismiss \(preset.name)")
        }.foregroundStyle(best ? Color.blueInk : Color.ink)
            .background(best ? Color.wash : Color.sheet, in: RoundedRectangle(cornerRadius: 12))
            .overlay(RoundedRectangle(cornerRadius: 12).stroke(best ? Color.blueInk : Color.line, lineWidth: 0.7).allowsHitTesting(false))
    }
}

// MARK: More fields

/// Groups that stay closed until they are needed. Closed, each still says what it holds.
struct MoreFields: View {
    @Environment(Planner.self) var model
    @Bindable var form: Creation
    var focus: FocusState<CreationFocus?>.Binding
    var body: some View {
        let task = form.task, read = form.reading
        VStack(spacing: 0) {
            group("Description", "text.alignleft", task.notes.nonemptyLines.first) { entry("Add a description", $form.task.notes, 3) }
            Divider()
            group("Duration and more blocks", "timer", task.more.isEmpty ? read.work.flatMap { $0.time == nil ? nil : $0.durationMin.durationLabel }
                  : amount(task.more.count + (read.work == nil ? 0 : 1), "block")) { BlockList(form: form, read: read) }
            Divider()
            if form.scene == nil {
                group("Subtasks", "checklist", number(task.steps.filter { !$0.title.clean.isEmpty }.count)) { StepList(form: form, focus: focus) }
                Divider()
            }
            group("Tags", "tag", task.allTags.isEmpty ? nil : task.allTags.map { "#" + $0 }.joined(separator: ", ")) { tags }
            Divider()
            group("Links", "globe", number(task.allLinks.count)) {
                entry("Links, one per line", $form.task.links, 2).textInputAutocapitalization(.never).autocorrectionDisabled().keyboardType(.URL)
            }
            Divider()
            group("Waits on / Blocks", "link", number(task.waitsOn.count + task.holdsUp.count)) { LinkedTasks(form: form) }
            if form.scene == nil {
                Divider()
                group("Tracker", "chart.line.uptrend.xyaxis", model.trackerName(task)) { TrackerChoice(form: form) }
            }
        }.surface()
    }
    private func number(_ n: Int) -> String? { n == 0 ? nil : String(n) }
    private func group(_ title: String, _ icon: String, _ value: String?, @ViewBuilder _ fields: () -> some View) -> some View {
        FieldRow(title: title, icon: icon, value: value, group: true, open: form.task.open.contains(title), toggle: {
            if let at = form.task.open.firstIndex(of: title) { form.task.open.remove(at: at) }
            else { form.task.open.append(title); if focus.wrappedValue == .title { focus.wrappedValue = nil } }
        }, fields: fields)
    }
    private func entry(_ prompt: String, _ text: Binding<String>, _ lines: Int) -> some View {
        TextField(prompt, text: text, prompt: Text(prompt).foregroundStyle(Color.muted), axis: .vertical).lineLimit(lines...10).padding(12).background(Color.tray, in: RoundedRectangle(cornerRadius: 10))
    }
    @ViewBuilder private var tags: some View {
        entry("Tags, separated by commas", $form.task.tags, 1)
        let uses = Dictionary(grouping: model.state.visible.flatMap(\.tags), by: \.self).mapValues(\.count)
        let used = uses.sorted { ($1.value, $0.key) < ($0.value, $1.key) }.map(\.key).filter { !form.task.allTags.contains($0) }.prefix(8)
        if !used.isEmpty {
            Wrap {
                ForEach(used, id: \.self) { tag in
                    Choice("#" + tag, on: false) { form.task.tags = (form.task.tags.wordsByComma + [tag]).joined(separator: ", ") }
                }
            }
        }
    }
}
private struct BlockList: View {
    @Environment(Planner.self) var model
    let form: Creation
    let read: Reading
    @State private var open: Int?
    var body: some View {
        // How long the work takes. Without a day yet, one is suggested before the deadline.
        if read.work == nil || read.work?.time != nil {
            Wrap {
                ForEach([15, 30, 45, 60, 90], id: \.self) { minutes in
                    Choice(minutes.durationLabel, on: read.work?.durationMin == minutes) {
                        var work = read.work ?? model.suggestWork(before: read.due, minutes: minutes)
                        work.durationMin = minutes
                        form.task.setWork(work)
                    }
                }
            }
        }
        ForEach(Array(form.task.more.enumerated()), id: \.offset) { index, block in
            VStack(alignment: .leading, spacing: 0) {
                FieldRow(title: "Time block \(index + 2)", icon: "clock", value: model.label(block, form.scene?.days), open: open == index, toggle: { open = open == index ? nil : index },
                         clear: { form.task.more.remove(at: index); open = nil }) {
                    BlockFields(block: Binding(get: { form.task.more.indices.contains(index) ? form.task.more[index] : block },
                                               set: { if form.task.more.indices.contains(index) { form.task.more[index] = $0 } }))
                }
                if read.due.map({ block.end > $0.closes }) == true { LateWork(block: block, due: read.due, days: form.scene?.days).padding(.leading, 48).padding(.bottom, 10) }
            }.surface()
        }
        Button { add() } label: { Label("Add time block", systemImage: "plus").link() }
    }
    /// The first block goes in the row above. The next ones follow a day after the last.
    private func add() {
        guard var next = form.task.more.last ?? read.work else { form.task.setWork(model.suggestWork(before: read.due)); return }
        next.date = Dates.day((next.date.planDate ?? model.now).daysLater(1))
        next.epochMillis = nil
        form.task.more.append(next)
        open = form.task.more.count - 1
    }
}
private struct StepList: View {
    @Bindable var form: Creation
    var focus: FocusState<CreationFocus?>.Binding
    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            ForEach(Array(form.task.steps.enumerated()), id: \.element.id) { index, step in
                HStack(spacing: 8) {
                    Image(systemName: "circle").iconFont(16, weight: .light).foregroundStyle(Color.muted)
                    TextField("Subtask", text: Binding(get: { step.title }, set: { title in
                        if let at = form.task.steps.firstIndex(where: { $0.id == step.id }) { form.task.steps[at].title = title }
                    })).frame(minHeight: 44).submitLabel(.next).focused(focus, equals: .step(step.id))
                        .onSubmit { if !step.title.clean.isEmpty { add(at: form.task.steps.branchEnd(index), depth: step.depth) } }
                        .accessibilityValue(step.title + (step.depth > 0 ? ", level \(step.depth + 1)" : ""))
                    Menu {
                        if let above = form.task.steps.above(index) {
                            Button("Make it a step of “\(above.title.clean.isEmpty ? "Subtask" : above.title)”", systemImage: "increase.indent") { form.task.steps.nest(index, by: 1) }
                        }
                        if step.depth > 0 { Button("Move out one level", systemImage: "decrease.indent") { form.task.steps.nest(index, by: -1) } }
                        Button("Remove", systemImage: "trash", role: .destructive) { form.task.steps.removeSubrange(index..<form.task.steps.branchEnd(index)) }
                    } label: { Image(systemName: "ellipsis").foregroundStyle(Color.muted).frame(width: 44, height: 44) }
                        .accessibilityLabel("Options for " + (step.title.clean.isEmpty ? "subtask" : step.title))
                }.padding(.leading, CGFloat(min(step.depth, 5)) * 20)
            }
            Button { add(at: form.task.steps.count, depth: 0) } label: { Label("Add subtask", systemImage: "plus").link() }
        }
    }
    private func add(at index: Int, depth: Int) {
        let step = NewStep(depth: depth)
        form.task.steps.insert(step, at: index)
        // The row has to be on screen before it can take the keyboard.
        Task { focus.wrappedValue = .step(step.id) }
    }
}
private struct LinkedTasks: View {
    @Environment(Planner.self) var model
    @Bindable var form: Creation
    private struct Side: Identifiable { let id: String; let ids: WritableKeyPath<NewTask, [String]> }
    @State private var adding: Side?
    var body: some View {
        side("Waits on", \.waitsOn, form.scene == nil ? "Add a task to wait on" : "Add a step to wait on")
        if let missing = form.task.suggestion?.prerequisites.nonempty(model.state, parent: form.parent) {
            Text("No open task matches \(missing.quotedList).").font(.type(.bodySm)).foregroundStyle(Color.muted)
        }
        side("Blocks", \.holdsUp, form.scene == nil ? "Add a task this blocks" : "Add a step this blocks")
            .sheet(item: $adding) { side in
                TaskPicker(title: side.id, before: side.ids == \.waitsOn, form: form) { form.task[keyPath: side.ids].append($0) }.font(.bodyText()).tint(.blueInk)
            }
    }
    private func side(_ title: String, _ ids: WritableKeyPath<NewTask, [String]>, _ button: String) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(title).sectionLabel()
            ForEach(form.task[keyPath: ids], id: \.self) { id in
                let name = form.scene?.name(id) ?? model.state.item(id)?.title ?? "Private task"
                HStack {
                    Text(name).foregroundStyle(Color.ink)
                    Spacer(minLength: 0)
                    Button { form.task[keyPath: ids].removeAll { $0 == id } } label: {
                        Image(systemName: "xmark").iconFont(13, weight: .semibold).foregroundStyle(Color.muted).frame(width: 44, height: 44)
                    }.accessibilityLabel("Remove \(name)")
                }
            }
            Button { adding = Side(id: title, ids: ids) } label: { Label(button, systemImage: "plus").link() }
        }
    }
}
private extension [String] {
    /// The names no open task has, or nil when there are none.
    func nonempty(_ state: LibraryState, parent: String?) -> [String]? {
        let missing = state.unmatchedPrerequisites(self, parent: parent)
        return missing.isEmpty ? nil : missing
    }
}
private struct TaskPicker: View {
    @Environment(Planner.self) var model
    @Environment(\.dismiss) var dismiss
    let title: String
    let before: Bool
    let form: Creation
    let choose: (String) -> Void
    @State private var query = ""
    var body: some View {
        NavigationStack {
            let steps = form.scene?.linkable(before: before, matching: query) ?? []
            let tasks = form.scene == nil ? model.state.linkable(to: form.task, parent: form.parent, matching: query) : []
            List {
                ForEach(steps) { step in
                    Button { choose(step.id); dismiss() } label: { Text(step.title).foregroundStyle(Color.ink).multilineTextAlignment(.leading) }
                }
                if steps.isEmpty && tasks.isEmpty { Text(form.scene == nil ? "No matching tasks" : "No matching steps").foregroundStyle(Color.muted) }
                ForEach(tasks) { task in
                    Button { choose(task.id); dismiss() } label: {
                        VStack(alignment: .leading) {
                            Text(task.title).foregroundStyle(Color.ink)
                            Text(model.state.folder(task.listId)?.name ?? "Inbox").foregroundStyle(Color.muted).font(.type(.bodySm))
                        }.multilineTextAlignment(.leading)
                    }
                }
            }.navigationTitle(title).navigationBarTitleDisplayMode(.inline).searchable(text: $query)
                .toolbar { Button("Cancel") { dismiss() } }
        }
    }
}
private struct TrackerChoice: View {
    @Environment(Planner.self) var model
    let form: Creation
    @State private var editing: Tracker?
    var body: some View {
        let trackers = model.state.tracking.active
        if trackers.isEmpty { Text("Add a tracker in Track first.").font(.type(.bodySm)).foregroundStyle(Color.muted) }
        Wrap {
            ForEach(trackers) { t in
                let on = form.task.tracker?.trackerId == t.id
                Choice(model.state.tracking.displayName(t), on: on) {
                    if t.locked { Task { await model.unlock() } }
                    else { form.task.tracker = on ? nil : TrackerPick(trackerId: t.id) }
                }
            }
        }
        if let pick = form.task.tracker, let linked = model.state.tracking.item(pick.trackerId), !linked.locked {
            Text("Logged when the task is done.").font(.type(.bodySm)).foregroundStyle(Color.muted)
            Button { editing = linked } label: {
                HStack {
                    Text("What it logs").foregroundStyle(Color.ink)
                    Spacer(minLength: 12)
                    Text(pick.values.isEmpty ? "Not set" : linked.summary(pick.values, model.state.settings.timeFormat)).font(.type(.labelLg))
                        .foregroundStyle(pick.values.isEmpty ? Color.muted : Color.blueInk).multilineTextAlignment(.trailing)
                    Image(systemName: "chevron.right").iconFont(13, weight: .semibold).foregroundStyle(Color.muted)
                }.frame(minHeight: 44).contentShape(Rectangle())
            }.sheet(item: $editing) { tracker in
                TrackLog(context: LogContext(tracker: tracker, prefills: pick.values)) { form.task.tracker = TrackerPick(trackerId: tracker.id, values: $0) }
                    .font(.bodyText()).tint(.blueInk)
            }
        }
    }
}
