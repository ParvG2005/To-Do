import SwiftUI

/// One template before it is added: its dates, where it goes and every step. Nothing is saved until Add.
struct TemplateScreen: View {
    @Environment(Planner.self) private var model
    @State private var use: TemplateUse
    @State private var latest: TemplateView?
    /// Whether each list of warnings is open. Until it is tapped, a short one is.
    @State private var pastOpen: Bool?
    @State private var overlapsOpen: Bool?
    @State private var renaming: TemplateEntry?
    @State private var question: String?
    private struct Reading: Hashable { let use: TemplateUse; let change: Int }

    init(id: String) { _use = State(initialValue: TemplateUse(id: id)) }

    var body: some View {
        // What was read while Private was open is not shown once it is locked.
        let view = latest.flatMap { $0.unlocked && !model.state.unlocked ? nil : $0 }
        Group {
            if let view, let entry = view.entry { page(view, entry) } else { empty(view != nil) }
        }.frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top).background(Color.paper)
            .task(id: Reading(use: use, change: model.changes)) {
                let read = await model.view(use)
                if !Task.isCancelled { latest = read }
            }
            .onChange(of: model.state.unlocked) {
                guard !model.state.unlocked else { return }
                renaming = nil
                if !model.state.isPublicList(use.listId) { use.listId = nil }
            }
            .renameTemplate($renaming)
            .alert(question ?? "", isPresented: Binding(get: { question != nil }, set: { if !$0 { question = nil } })) {
                Button("Add another copy") { add(again: true) }
                Button("Cancel", role: .cancel) {}
            } message: { Text("The copy you have stays as it is.") }
    }

    private var back: String { model.path.dropLast().last == .templates ? "Templates" : model.backTitle }
    private func empty(_ read: Bool) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            NavBack(title: back)
            if read {
                let locked = !model.state.unlocked && model.state.folders.contains(where: \.isPrivate)
                Text(locked ? "This template is no longer available, or it is Private." : "This template is no longer available.")
                if locked { Button("Unlock") { Task { await model.unlock() } }.frame(minHeight: 44).foregroundStyle(Color.blueInk) }
            }
        }.padding(.horizontal, 20).frame(maxWidth: .infinity, alignment: .leading)
    }

    private func page(_ view: TemplateView, _ entry: TemplateEntry) -> some View {
        let out = Set(use.skip), rows = view.rows.without(out)
        let kept = rows.filter { !out.contains($0.id) }.map(\.step)
        let titles = Dictionary(view.rows.map { ($0.id, $0.step.title) }) { a, _ in a }
        let past = kept.filter(\.past), busy = kept.filter { !$0.overlaps.isEmpty }
        return ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                about(entry)
                VStack(spacing: 0) {
                    if let preview = view.preview { dates(preview, entry) }
                    TemplateListRow(entry: entry, chosen: $use.listId, name: view.preview?.listName)
                }.surface().padding(.bottom, 12)
                if let problem = view.problem { Text(problem).foregroundStyle(Color.signal).padding(.vertical, 8) }
                warning("clock.arrow.circlepath", past, past.count == 1 ? "1 step is in the past" : "\(past.count) steps are in the past", $pastOpen) { [model.whenText($0)] }
                warning("square.on.square", busy, busy.count == 1 ? "1 step overlaps other work" : "\(busy.count) steps overlap other work", $overlapsOpen) { $0.overlaps.map(model.overlapText) }
                if view.preview != nil {
                    let all = view.rows.count - 1
                    Text("Steps · " + (kept.count - 1 == all ? "\(all)" : "\(kept.count - 1) of \(all)")).sectionLabel().padding(.top, 10).padding(.bottom, 8)
                    ForEach(rows) { row in
                        TemplateStepLine(entry: entry, row: row, on: !out.contains(row.id), titles: titles, common: rows.first?.step.tags ?? []) { toggle(row.id) }
                            .rowSurface(first: row.id == rows.first?.id, last: row.id == rows.last?.id)
                    }
                }
            }.padding(.horizontal, 20).padding(.bottom, 20)
        }
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if view.preview != nil {
                VStack(spacing: 0) {
                    Divider()
                    Button { add() } label: { Text(kept.count == 1 ? "Add task" : "Add " + stepCount(kept.count - 1)).fullButton() }
                        .accessibilityIdentifier("AddTemplate").padding(.horizontal, 20).padding(.vertical, 10)
                }.background(Color.paper)
            }
        }
    }

    private func about(_ entry: TemplateEntry) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                NavBack(title: back)
                Spacer()
                Menu { TemplateOptions(entry: entry) { renaming = entry } } label: { Image(systemName: "ellipsis").frame(width: 44, height: 44) }
                    .accessibilityLabel("Template options")
            }
            Text(entry.name).font(.head(28)).accessibilityAddTraits(.isHeader)
            if !entry.summary.isEmpty { Text(entry.summary) }
            if entry.customised { ChangedMark() }
            if entry.updated {
                Text("Daylight has a newer version of this template. Reset it to get the new steps.").font(.type(.bodySm)).foregroundStyle(Color.muted)
            }
            if let day = entry.addedDay {
                Label("Already added on \(day)", systemImage: "checkmark").labelStyle(TightLabel()).font(.type(.bodySm)).foregroundStyle(Color.muted)
            }
        }.padding(.bottom, 16)
    }

    /// The first and the last day. Choosing one moves the other: a template keeps its length.
    @ViewBuilder private func dates(_ preview: TemplatePreview, _ entry: TemplateEntry) -> some View {
        if preview.steps.contains(where: { $0.deadline != nil || !$0.blocks.isEmpty || $0.repeatRule != nil }) {
            let ends = preview.steps.first?.deadline != nil
            let first = date("Start", use.start ?? preview.start) { use.start = $0; use.deadline = nil }
            let last = date(ends ? "Deadline" : "Last day", use.deadline ?? preview.deadline) { use.deadline = $0; use.start = nil }
            if !ends && entry.days == 0 { first }
            else if preview.byDeadline { last; Divider(); first }
            else { first; Divider(); last }
            Divider()
        }
    }
    private func date(_ title: String, _ day: String, _ choose: @escaping (String) -> Void) -> some View {
        TemplateField(title: title, icon: title == "Start" ? "calendar" : "flag") {
            DatePicker(title, selection: Binding(get: { day.planDate ?? model.now }, set: { choose(Dates.day($0)) }), displayedComponents: .date).labelsHidden()
        }
    }

    /// The steps something is wrong with, under a heading that opens and closes them.
    @ViewBuilder private func warning(_ icon: String, _ steps: [TemplateStep], _ title: String, _ choice: Binding<Bool?>, _ lines: @escaping (TemplateStep) -> [String]) -> some View {
        if !steps.isEmpty {
            let open = choice.wrappedValue ?? (steps.count <= 3)
            Button { choice.wrappedValue = !open } label: {
                HStack(spacing: 10) {
                    Image(systemName: icon).iconFont(16).frame(width: 26).accessibilityHidden(true)
                    Text(title).font(.type(.titleMd)).multilineTextAlignment(.leading)
                    Spacer(minLength: 0)
                    Image(systemName: open ? "chevron.up" : "chevron.down").iconFont(13, weight: .semibold).foregroundStyle(Color.muted).accessibilityHidden(true)
                }.padding(.horizontal, 12).padding(.vertical, 6).frame(minHeight: 52).contentShape(Rectangle())
            }.buttonStyle(.plain).foregroundStyle(Color.ink).accessibilityValue(open ? "Expanded" : "Collapsed").rowSurface(first: true, last: !open)
            if open {
                ForEach(steps) { step in
                    VStack(alignment: .leading, spacing: 2) {
                        Text(step.title)
                        ForEach(lines(step), id: \.self) { LengthText($0).font(.type(.bodySm)).foregroundStyle(Color.muted) }
                    }.padding(.leading, 48).padding(.trailing, 14).padding(.vertical, 8).frame(maxWidth: .infinity, alignment: .leading)
                        .accessibilityElement(children: .combine).rowSurface(first: false, last: step.id == steps.last?.id)
                }
            }
            Color.clear.frame(height: 12).accessibilityHidden(true)
        }
    }

    private func toggle(_ id: String) {
        if let at = use.skip.firstIndex(of: id) { use.skip.remove(at: at) } else { use.skip.append(id) }
    }
    private func add(again: Bool = false) {
        guard let view = latest, let entry = view.entry, let preview = view.preview else { return }
        var wanted = use
        wanted.key = preview.key
        wanted.again = again
        if case .copy(let text) = model.addTemplate(wanted, entry.name) { question = text }
    }
}

/// A field of the preview: its name and a control, on one line or under each other at large text sizes.
private struct TemplateField<Control: View>: View {
    @Environment(\.dynamicTypeSize) private var textSize
    let title, icon: String
    @ViewBuilder let control: Control
    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: icon).iconFont(16).foregroundStyle(Color.muted).frame(width: 26).accessibilityHidden(true)
            let layout = textSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4)) : AnyLayout(HStackLayout(spacing: 12))
            layout {
                Text(title).font(.type(.bodyLg)).frame(maxWidth: .infinity, alignment: .leading)
                control
            }
        }.padding(.horizontal, 12).padding(.vertical, 6).frame(minHeight: 52)
    }
}

/// Where the work goes. A Private template keeps to its own list unless another one is chosen.
private struct TemplateListRow: View {
    @Environment(Planner.self) private var model
    let entry: TemplateEntry
    @Binding var chosen: String?
    let name: String?
    @State private var naming = false
    var body: some View {
        let shown = name ?? chosen.flatMap { model.state.folder($0)?.name } ?? "Choose a list"
        Menu {
            if !entry.isPrivate { choice("Inbox", "tray", nil) }
            ForEach(model.state.folders) { folder in
                if folder.isPrivate && !model.state.unlocked {
                    Button("Private", systemImage: "lock") { Task { if await model.unlock() { chosen = folder.id } } }
                } else { choice(folder.name, folder.isPrivate ? "lock" : "list.bullet", folder.id) }
            }
            Button("New list", systemImage: "plus") { naming = true }
        } label: {
            TemplateField(title: "List", icon: "tray") {
                HStack(spacing: 6) {
                    Text(shown).font(.type(.labelLg)).multilineTextAlignment(.leading)
                    Image(systemName: "chevron.up.chevron.down").iconFont(12, weight: .semibold).accessibilityHidden(true)
                }.foregroundStyle(Color.blueInk)
            }.contentShape(Rectangle())
        }.foregroundStyle(Color.ink).accessibilityLabel("List").accessibilityValue(shown)
            .sheet(isPresented: $naming) { FolderEditor(id: nil) { chosen = $0 } }
            .onChange(of: model.state.unlocked) { if !model.state.unlocked { naming = false } }
    }
    private func choice(_ name: String, _ icon: String, _ id: String?) -> some View {
        Toggle(isOn: Binding(get: { chosen == id }, set: { _ in chosen = id })) { Label(name, systemImage: icon) }
    }
}

private struct TemplateStepLine: View {
    @Environment(Planner.self) private var model
    let entry: TemplateEntry
    let row: TemplateRow
    let on: Bool
    let titles: [String: String]
    /// Tags of the main task. Steps don't repeat them.
    let common: [String]
    let toggle: () -> Void
    var body: some View {
        if row.depth == 0 { line.accessibilityElement(children: .combine).accessibilityValue("Main task") }
        else {
            Button(action: toggle) { line.contentShape(Rectangle()) }.buttonStyle(.plain)
                .accessibilityAddTraits(.isToggle).accessibilityValue((on ? "Included" : "Left out") + ", Level \(row.depth)")
        }
    }
    private var line: some View {
        HStack(alignment: .top, spacing: 0) {
            Image(systemName: row.depth == 0 ? entry.symbol : on ? "checkmark.circle.fill" : "circle").iconFont(row.depth == 0 ? 18 : 22, weight: row.depth == 0 ? .regular : .light)
                .foregroundStyle(row.depth > 0 && on ? Color.blueInk : Color.muted).frame(width: 48).frame(minHeight: 32).accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 3) {
                Text(row.step.title).font(.type(row.under > 0 ? .titleMd : .bodyLg)).foregroundStyle(on ? Color.ink : Color.muted).padding(.top, 4)
                if on { said } else if row.under > 0 { Text(stepCount(row.under) + " left out").font(.type(.bodySm)).foregroundStyle(Color.muted) }
            }.multilineTextAlignment(.leading)
            Spacer(minLength: 0)
        }.padding(.vertical, 8).padding(.leading, CGFloat(min(max(row.depth - 1, 0), 3)) * 20).padding(.trailing, 14).frame(minHeight: 52)
    }
    @ViewBuilder private var said: some View {
        let step = row.step
        let tags = row.depth == 0 ? step.tags : step.tags.filter { !common.contains($0) }
        let about = [model.whenText(step), step.priority == "none" ? "" : step.priority.capitalized + " priority", tags.map { "#" + $0 }.joined(separator: " ")]
            .filter { !$0.isEmpty }.joined(separator: " · ")
        if !about.isEmpty {
            if step.repeatRule == nil { LengthText(about).font(.type(.bodySm)).foregroundStyle(Color.muted) }
            else { Label { LengthText(about) } icon: { Image(systemName: "repeat").foregroundStyle(Color.plum) }.labelStyle(TightLabel()).font(.type(.bodySm)).foregroundStyle(Color.muted) }
        }
        ForEach(Array(model.facts(step, titles).enumerated()), id: \.offset) { _, fact in
            Label { LengthText(fact.text) } icon: { Image(systemName: fact.icon) }.labelStyle(TightLabel())
                .font(.type(.bodySm)).foregroundStyle(fact.strong ? Color.ink : Color.muted)
        }
    }
}
