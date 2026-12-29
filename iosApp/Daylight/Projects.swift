import SwiftUI
import UniformTypeIdentifiers

/// One more thing that can be done with a row, from its menu and from VoiceOver.
struct RowAction: Identifiable {
    let title, icon: String
    let run: () -> Void
    var id: String { title }
}
/// What a page adds to a task row.
struct LineExtra: ViewModifier {
    var open: (() -> Void)?
    var addStep: (() -> Void)?
    var actions = [RowAction]()
    var value: String?
    func body(content: Content) -> some View {
        if let value {
            content.accessibilityValue(value).accessibilityActions {
                if let addStep { Button("Add step", action: addStep) }
                ForEach(actions) { Button($0.title, action: $0.run) }
            }
        } else { content }
    }
}

/// The tasks a step is in. Each opens its own branch.
struct WayBack: View {
    @Environment(Planner.self) private var model
    let parents: [Item]
    var body: some View {
        if !parents.isEmpty {
            Wrap(spacing: 2) {
                ForEach(parents) { parent in
                    Button { model.show(.project(parent.id)) } label: {
                        HStack(spacing: 6) {
                            Text(parent.title).lineLimit(1).truncationMode(.tail).foregroundStyle(Color.blueInk)
                            Image(systemName: "chevron.right").iconFont(10, weight: .semibold).foregroundStyle(Color.muted).accessibilityHidden(true)
                        }.font(.type(.bodyMd)).frame(minWidth: 44, minHeight: 44, alignment: .leading).padding(.trailing, 4).contentShape(Rectangle())
                    }.buttonStyle(.plain).accessibilityLabel(parent.title).accessibilityHint("Opens its project")
                }
            }
        }
    }
}

// MARK: The project

struct ProjectScreen: View {
    @Environment(Planner.self) private var model
    let id: String
    var body: some View {
        if let root = model.tasksById[id] {
            ProjectSteps(root: root, place: model.place(id))
        } else { MissingRecord() }
    }
}
private struct ProjectSteps: View {
    private struct Reading: Hashable { let change: Int; let hide: Bool }
    @Environment(Planner.self) private var model
    @Environment(\.dynamicTypeSize) private var textSize
    let root: Item
    @Bindable var place: ProjectPlace
    /// The task that gets the next new step.
    @State private var adding: String?
    @State private var moving: Item?
    @State private var drag = StepHold()
    /// Scrolled past its last row, with empty space below.
    @State private var pastEnd = false
    var body: some View {
        let project = model.project(root.id), readOnly = model.state.folder(root.listId)?.archived == true
        let rows = (project?.rows ?? []).filter { model.tasksById[$0.id] != nil }
        let shown = place.shown(rows), folds = place.folds(rows)
        let beside = Dictionary(grouping: rows, by: \.parentId).mapValues { $0.map(\.id) }
        let done = place.hide ? project?.hidden ?? 0 : rows.count(where: \.done)
        VStack(spacing: 0) {
            if model.selecting { SelectionHeader(items: shown.compactMap { model.tasksById[$0.id] }).padding(.horizontal, 20) }
            else { bar(rows.isEmpty) }
            ScrollViewReader { scroll in ScrollView {
                LazyVStack(alignment: .leading, spacing: 0) {
                    head(rows, folds, done).id("head")
                    let new = newAt(shown)
                    ForEach(Array(shown.enumerated()), id: \.element.id) { index, row in
                        if let item = model.tasksById[row.id] {
                            line(item, row, shown, folds, beside[row.parentId] ?? [], readOnly)
                                .rowSurface(first: index == 0, last: index == shown.count - 1 && readOnly)
                        }
                        if index + 1 == new, adding != root.id { box(shown.first { $0.id == adding }?.depth ?? 0, scroll) }
                    }
                    if !readOnly { end(rows, done, project != nil, scroll).id("end") }
                    OrbClearance().id("tail")
                }.scrollTargetLayout().padding(.horizontal, 20)
                    .onGeometryChange(for: Bool.self) { page in
                        let own = page.frame(in: .scrollView), seen = page.bounds(of: .scrollView)?.height ?? 0
                        return own.minY < -1 && own.maxY < seen - 1
                    } action: { pastEnd = $0 }
            }.scrollPosition(id: $place.row, anchor: .top).scrollDismissesKeyboard(.interactively)
                // The box for a new step goes with the keyboard, and the page can stay pushed up over empty space.
                .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardDidHideNotification)) { _ in
                    if pastEnd { withAnimation { scroll.scrollTo("tail", anchor: .bottom) } }
                }
            }
        }.background(Color.paper)
            .task(id: Reading(change: model.changes, hide: place.hide)) { await model.readProject(root.id) }
            .sheet(item: $moving) { MoveStepSheet(root: root, step: $0, steps: rows.compactMap { model.tasksById[$0.id] }).font(.bodyText()).tint(.blueInk) }
    }
    private func bar(_ empty: Bool) -> some View {
        HStack(spacing: 4) {
            NavBack(title: "Back")
            Spacer()
            BarButton(title: "Details") { model.show(.item(root.id)) }
            Menu {
                Button("Select steps", systemImage: "checkmark.circle") { adding = nil; model.selecting = true }.disabled(empty)
                HistoryButtons()
            } label: { Image(systemName: "ellipsis").frame(width: 44, height: 44) }.accessibilityLabel("Project menu")
        }.foregroundStyle(Color.blueInk).padding(.horizontal, 20)
    }
    private func head(_ rows: [ProjectView.Row], _ folds: Set<String>, _ done: Int) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            WayBack(parents: model.parents(root.id))
            Text(root.title).font(.head(28)).tracking(-0.4).strikethrough(root.done).accessibilityAddTraits(.isHeader)
            HStack(spacing: 10) {
                ProgressView(value: Double(root.completed), total: Double(max(1, root.total))).tint(.moss).accessibilityHidden(true)
                Text("\(root.completed) of \(root.total) complete").font(.bodyText(14)).foregroundStyle(Color.muted).layoutPriority(1)
            }
            if !model.selecting, !folds.isEmpty || done > 0 {
                Wrap {
                    if done > 0 { chip(place.hide ? "Show \(done) completed" : "Hide \(done) completed", on: place.hide) { place.hide.toggle() } }
                    if !folds.isSubset(of: place.folded) { chip("Collapse all") { place.folded.formUnion(folds) } }
                    if !folds.isDisjoint(with: place.folded) { chip("Expand all") { place.folded.subtract(folds) } }
                }
            }
        }.padding(.bottom, 12).frame(maxWidth: .infinity, alignment: .leading)
    }
    private func chip(_ name: String, on: Bool = false, _ action: @escaping () -> Void) -> some View {
        Button(action: action) { Text(name).chip(active: on).frame(minHeight: 44).contentShape(Rectangle()) }.buttonStyle(.plain)
    }
    /// The box for a new step stands where the step will be: after the last one in its task.
    private func newAt(_ shown: [ProjectView.Row]) -> Int? {
        guard let at = shown.firstIndex(where: { $0.id == adding }) else { return nil }
        return at + 1 + shown[(at + 1)...].prefix { $0.depth > shown[at].depth }.count
    }
    private func box(_ depth: Int, _ scroll: ScrollViewProxy) -> some View {
        NewStepBox(parent: adding.flatMap { model.tasksById[$0] }, indent: indent(depth + 1), reveal: { scroll.scrollTo("new", anchor: .center) }) { adding = nil }.rowSurface(first: false, last: false).id("new")
    }
    private func add(_ parent: String) { place.folded.remove(parent); adding = parent }
    private func indent(_ depth: Int) -> CGFloat { CGFloat(min(max(depth - 1, 0), 5)) * (textSize.isAccessibilitySize ? 8 : 14) }

    private func line(_ item: Item, _ row: ProjectView.Row, _ shown: [ProjectView.Row], _ folds: Set<String>, _ beside: [String], _ readOnly: Bool) -> some View {
        let opens = folds.contains(row.id), folded = place.folded.contains(row.id), over = drag.aim?.on == row.id ? drag.aim : nil, large = textSize.isAccessibilitySize
        var extra = LineExtra(value: "Level \(row.depth), \(item.completed) of \(item.total) complete")
        if !readOnly {
            extra.addStep = { add(row.id) }
            extra.actions = model.places(item.id, beside: beside) + [RowAction(title: "Move to…", icon: "arrow.up.arrow.down") { moving = item }]
        }
        extra.actions.append(RowAction(title: "Show only this branch", icon: "arrow.turn.down.right") { model.path.append(.project(row.id)) })
        let fold = Button { if folded { place.folded.remove(row.id) } else { place.folded.insert(row.id) } } label: {
            Image(systemName: folded ? "chevron.right" : "chevron.down").iconFont(12, weight: .semibold).foregroundStyle(Color.muted).frame(width: 44, height: 44).contentShape(Rectangle())
        }.buttonStyle(.borderless).accessibilityLabel("Steps of \(item.title)").accessibilityValue(folded ? "Collapsed" : "Expanded")
        let grip = Image(systemName: over?.where == "into" ? "arrow.turn.down.right" : "line.3.horizontal").iconFont(14).foregroundStyle(over == nil ? Color.muted : Color.blueInk)
            .frame(width: 44, height: 44).contentShape(Rectangle()).accessibilityLabel("Move \(item.title)")
            .onDrag { drag = StepHold(id: row.id); return .ownStep } preview: { Text(item.title).font(.type(.bodyLg)).padding(.horizontal, 14).padding(.vertical, 10).background(Color.sheet) }
        return HStack(spacing: 0) {
            TaskLine(item: item, wash: false, extra: extra)
            // With large text the two stand above each other, so the title keeps its width.
            let ends = large ? AnyLayout(VStackLayout(spacing: 0)) : AnyLayout(HStackLayout(spacing: 0))
            ends {
                if opens { fold }
                if !readOnly && !model.selecting { grip }
            }
        }.padding(.leading, indent(row.depth))
            .background(over?.where == "into" || model.selecting && model.selected.contains(row.id) ? Color.wash : .clear)
            .overlay(alignment: over?.where == "before" ? .top : .bottom) {
                if let over, over.where != "into" { Rectangle().fill(Color.blueInk).frame(height: 3).padding(.leading, 14 + indent(row.depth)) }
            }
            .modifier(StepTarget(row: row.id, rows: shown, drag: $drag))
    }
    @ViewBuilder private func end(_ rows: [ProjectView.Row], _ done: Int, _ read: Bool, _ scroll: ScrollViewProxy) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            if read, rows.isEmpty, adding != root.id { Text(done > 0 ? "Every step is completed." : "No steps yet").foregroundStyle(Color.muted).padding(.horizontal, 14).padding(.top, 14) }
            if adding == root.id { NewStepBox(parent: root, indent: 0, reveal: { scroll.scrollTo("end", anchor: .center) }) { adding = nil } }
            else if !model.selecting {
                Button { add(root.id) } label: {
                    Label("Add step", systemImage: "plus").font(.type(.titleMd)).foregroundStyle(Color.blueInk)
                        .padding(.horizontal, 14).frame(maxWidth: .infinity, minHeight: 52, alignment: .leading).contentShape(Rectangle())
                }.buttonStyle(.plain).accessibilityIdentifier("AddStep")
            }
        }.frame(maxWidth: .infinity, alignment: .leading).rowSurface(first: rows.isEmpty, last: true)
            // A step dropped here becomes the last of the whole project.
            .onDrop(of: [.text], isTargeted: nil) { _ in
                defer { drag = StepHold() }
                guard let id = drag.id else { return false }
                model.moveStep(id, "into", root.id)
                return true
            }
    }
}

/// The step a finger holds, and where it would land.
struct StepHold: Equatable { var id: String?, aim: StepAim? }
private extension NSItemProvider {
    /// Only this app may take it.
    static var ownStep: NSItemProvider {
        let item = NSItemProvider()
        item.registerDataRepresentation(forTypeIdentifier: UTType.text.identifier, visibility: .ownProcess) { $0(Data(), nil); return nil }
        return item
    }
}
private struct StepTarget: ViewModifier {
    @Environment(Planner.self) private var model
    let row: String
    let rows: [ProjectView.Row]
    @Binding var drag: StepHold
    @State private var height: CGFloat = 56
    func body(content: Content) -> some View {
        content.onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height = $0 }
            .onDrop(of: [.text], delegate: StepLanding(row: row, height: height, rows: rows, drag: $drag) { model.moveStep($0, $1.where, $1.on) })
    }
}
private struct StepLanding: DropDelegate {
    let row: String
    let height: CGFloat
    let rows: [ProjectView.Row]
    @Binding var drag: StepHold
    let move: (String, StepAim) -> Void
    private func aim(_ info: DropInfo) {
        guard let id = drag.id else { return }
        let next = StepAim.at(info.location.y, height: height, dragged: id, on: row, rows)
        if drag.aim != next { drag.aim = next }
    }
    func validateDrop(info: DropInfo) -> Bool { drag.id != nil }
    func dropEntered(info: DropInfo) { aim(info) }
    func dropUpdated(info: DropInfo) -> DropProposal? { aim(info); return DropProposal(operation: .move) }
    func dropExited(info: DropInfo) { drag.aim = nil }
    func performDrop(info: DropInfo) -> Bool {
        aim(info)
        defer { drag = StepHold() }
        guard let id = drag.id, let aim = drag.aim else { return false }
        move(id, aim)
        return true
    }
}

/// A box for the next step. It stays open, so several can be typed one after another.
private struct NewStepBox: View {
    @Environment(Planner.self) private var model
    @Environment(\.verticalSizeClass) private var height
    let parent: Item?
    let indent: CGFloat
    /// Scrolls it into sight.
    let reveal: () -> Void
    let close: () -> Void
    @State private var title = ""
    @FocusState private var focused: Bool
    var body: some View {
        if let parent {
            let label = "New step in \(parent.title)"
            HStack(spacing: 0) {
                TextField(label, text: Binding(get: { title }, set: { new in
                    let done = new.isReturn(after: title)
                    title = new.oneLine
                    // The field keeps its words when they are taken away while it is still changing them.
                    if done { Task { add(parent) } }
                }), prompt: Text(label).foregroundStyle(Color.muted), axis: .vertical)
                    .lineLimit(1...4).submitLabel(.next).focused($focused).frame(minHeight: 52).accessibilityLabel(label).accessibilityIdentifier("NewStep")
                Button("Add") { add(parent) }.font(.type(.labelLg)).foregroundStyle(title.clean.isEmpty ? Color.muted : Color.blueInk)
                    .frame(minWidth: 44, minHeight: 44).disabled(title.clean.isEmpty)
                Button(action: close) { Image(systemName: "xmark").iconFont(13, weight: .semibold).foregroundStyle(Color.muted).frame(width: 44, height: 44).contentShape(Rectangle()) }
                    .accessibilityLabel("Stop adding steps")
            }.buttonStyle(.borderless).padding(.leading, 14 + indent).background(Color.wash)
                .task {
                    // The row has to be on screen before it can take the keyboard.
                    try? await Task.sleep(for: .milliseconds(80))
                    focused = true
                    // Above the keyboard, once it is there.
                    try? await Task.sleep(for: .milliseconds(450))
                    reveal()
                }
        }
    }
    private func add(_ parent: Item) {
        guard !title.clean.isEmpty else { return }
        var fields: [String: Any] = ["title": title.clean, "parentId": parent.id]
        fields["listId"] = parent.listId
        // On a phone on its side the message would hide this box and the step it is about.
        guard model.send("createTask", fields, toast: height == .compact ? nil : "Step added") else { return }
        title = ""
        Task {
            try? await Task.sleep(for: .milliseconds(250))
            reveal()
        }
    }
}

/// Beside or inside any other step of the project: first which one, then where.
private struct MoveStepSheet: View {
    @Environment(Planner.self) private var model
    @Environment(\.dismiss) private var dismiss
    let root, step: Item
    let steps: [Item]
    @State private var query = ""
    @State private var target: Item?
    var body: some View {
        NavigationStack {
            let own = Set(model.state.branch([step.id]).map(\.id))
            let found = ([root] + steps).filter { !own.contains($0.id) && (query.clean.isEmpty || $0.title.holds(query.clean)) }
            List {
                if found.isEmpty { Text("No matching steps").foregroundStyle(Color.muted) }
                ForEach(found) { item in
                    Button { if item.id == root.id { go("into", item) } else { target = item } } label: {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(item.title).foregroundStyle(Color.ink)
                            let way = model.parents(item.id).map(\.title).joined(separator: " › ")
                            Text(item.id == root.id ? "The whole project" : way).font(.type(.bodySm)).foregroundStyle(Color.muted)
                        }.multilineTextAlignment(.leading).frame(maxWidth: .infinity, minHeight: 44, alignment: .leading).contentShape(Rectangle())
                    }.accessibilityLabel(item.title)
                }
            }.scrollContentBackground(.hidden).background(Color.paper)
                .navigationTitle("Move “\(step.title)”").navigationBarTitleDisplayMode(.inline).searchable(text: $query, prompt: "Find a step")
                .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
                .confirmationDialog("Move “\(step.title)”", isPresented: Binding(get: { target != nil }, set: { if !$0 { target = nil } }), titleVisibility: .visible, presenting: target) { to in
                    Button("Before “\(to.title)”") { go("before", to) }
                    Button("After “\(to.title)”") { go("after", to) }
                    Button("Inside “\(to.title)”") { go("into", to) }
                    Button("Cancel", role: .cancel) {}
                }
        }.draft(false, isPrivate: !model.state.isPublic([root.id]))
    }
    private func go(_ place: String, _ to: Item) { dismiss(); model.moveStep(step.id, place, to.id) }
}

// MARK: Tasks that became ready

/// What one change made ready, when it is more than one task.
struct ReadyScreen: View {
    @Environment(Planner.self) private var model
    let ids: [String]
    var body: some View {
        let tasks = ids.compactMap { model.tasksById[$0] }
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                if model.selecting { SelectionHeader(items: tasks) } else { PageHeader(back: "Back", title: "Ready to start") }
                Text(counted(tasks.count, "task")).font(.bodyText(14)).foregroundStyle(Color.muted)
                if !tasks.isEmpty { TaskGroup(items: tasks) }
                OrbClearance()
            }.padding(20)
        }.background(Color.paper)
    }
}
