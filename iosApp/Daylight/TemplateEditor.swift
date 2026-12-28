import SwiftUI
import UniformTypeIdentifiers

/// Changes a template: its name, its steps, and every field of a step with the rows of New task. Nothing is saved
/// until Save, which is one change with one Undo. Tasks that were added from the template stay as they are.
struct TemplateEditor: View {
    @Environment(Planner.self) private var model
    /// Empty for a new template.
    let id: String
    @State private var missing = false
    var body: some View {
        if let draft = model.editing, draft.id == id { TemplateForm(draft: draft) }
        else {
            VStack(alignment: .leading, spacing: 12) {
                EditorHeader(title: "Edit template", leave: { model.modal = nil })
                if missing { Text("This template is no longer available.").padding(.horizontal, 20) }
                Spacer(minLength: 0)
            }.padding(.top, 14).frame(maxWidth: .infinity, alignment: .leading)
                .task { missing = await model.editTemplate(id) == nil }
        }
    }
}

private struct EditorHeader: View {
    @Environment(\.dynamicTypeSize) private var textSize
    let title: String
    let leave: () -> Void
    var save: (() -> Void)?
    var body: some View {
        ZStack {
            // At large text the two buttons need the whole line, and the title goes above the fields.
            if !textSize.isAccessibilitySize { Text(title).font(.type(.titleLg)).accessibilityAddTraits(.isHeader) }
            HStack {
                Button("Cancel", action: leave).frame(minWidth: 44, minHeight: 44)
                Spacer(minLength: 12)
                if let save { Button("Save", action: save).frame(minWidth: 44, minHeight: 44) }
            }.font(.type(.labelLg)).foregroundStyle(Color.blueInk)
        }.padding(.horizontal, 20)
    }
}

private struct TemplateForm: View {
    @Environment(Planner.self) private var model
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var textSize
    @Bindable var draft: TemplateDraft
    @FocusState private var focus: CreationFocus?
    @State private var leaving = false
    @State private var removing: NewStep?
    @State private var drag = StepDrag()

    var body: some View {
        let steps = draft.steps, waits = draft.waits, changed = draft.changed
        let title = draft.id.isEmpty ? "New template" : "Edit template"
        VStack(spacing: 0) {
            EditorHeader(title: title, leave: { if changed { leaving = true } else { dismiss() } }) { if draft.save() { dismiss() } }
            ScrollViewReader { page in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 0) {
                        if textSize.isAccessibilitySize { Text(title).font(.head(24)).accessibilityAddTraits(.isHeader).padding(.bottom, 8) }
                        about
                        Text("Steps · \(steps.count - 1)").sectionLabel().padding(.top, 20).padding(.bottom, 8)
                        ForEach(Array(steps.enumerated()), id: \.element.id) { index, row in
                            Group {
                                if draft.open == row.id, let form = draft.form {
                                    OpenStep(draft: draft, form: form, steps: steps, at: index, focus: $focus, page: page) { remove(row, index) }
                                } else if let fields = draft.fields(of: row.id) {
                                    ClosedStep(draft: draft, steps: steps, at: index, fields: fields, waits: waits[row.id] ?? [], drag: $drag) { remove(row, index) }
                                }
                            }.rowSurface(first: index == 0, last: false).id(row.id)
                        }
                        Button { draft.add(at: 0, inside: true) } label: {
                            Label("Add step", systemImage: "plus").font(.type(.titleMd)).foregroundStyle(Color.blueInk)
                                .padding(.horizontal, 14).frame(maxWidth: .infinity, minHeight: 52, alignment: .leading).contentShape(Rectangle())
                        }.buttonStyle(.plain).rowSurface(first: false, last: true)
                    }.padding(.horizontal, 20).padding(.top, 8).padding(.bottom, 20)
                }.scrollDismissesKeyboard(.interactively)
                    // The page follows the open step when it is new or moves out of sight.
                    .onChange(of: draft.open.flatMap { id in steps.firstIndex { $0.id == id } }) { _, at in
                        guard at != nil, let id = draft.open else { return }
                        Task {
                            try? await Task.sleep(for: .milliseconds(100))
                            withAnimation { page.scrollTo(id, anchor: .top) }
                        }
                    }
            }
        }.padding(.top, 14)
            .presentationDetents([.large])
            .draft(changed, isPrivate: draft.isPrivate)
            .alert("Discard changes?", isPresented: $leaving) {
                Button("Discard", role: .destructive) { dismiss() }
                Button("Keep editing", role: .cancel) {}
            } message: { Text("What you changed in this template hasn’t been saved.") }
            .alert("Remove “\(removing.map { draft.title($0.id) ?? "" } ?? "")”?", isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }), presenting: removing) { row in
                Button("Remove", role: .destructive) { draft.remove(row.id) }
                Button("Cancel", role: .cancel) {}
            } message: { row in
                let under = steps.firstIndex { $0.id == row.id }.map { steps.branchEnd($0) - $0 - 1 } ?? 0
                Text(under == 1 ? "Its step goes too." : "Its \(under) steps go too.")
            }
    }
    private var about: some View {
        VStack(alignment: .leading, spacing: 10) {
            VStack(spacing: 0) {
                field("Name", $draft.name)
                Divider()
                field("What it is for", $draft.summary)
            }.surface()
            Text("Day 1 is today while you edit. The real dates are set when you add the template.").font(.type(.bodySm)).foregroundStyle(Color.muted)
        }
    }
    private func field(_ label: String, _ text: Binding<String>) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(label).font(.type(.bodySm)).foregroundStyle(Color.muted).accessibilityHidden(true)
            TextField(label, text: text, prompt: Text(verbatim: ""), axis: .vertical).font(.type(.bodyLg)).lineLimit(1...10).frame(minHeight: 28)
                .accessibilityLabel(label).accessibilityIdentifier("Template " + label)
        }.padding(.horizontal, 14).padding(.vertical, 8).frame(minHeight: 52)
    }
    private func remove(_ row: NewStep, _ at: Int) {
        if draft.steps.branchEnd(at) == at + 1 { draft.remove(row.id) } else { removing = row }
    }
}

/// The step being dragged, and where it would land: next to the step `on`, or `into` it.
private struct StepDrag: Equatable { var id: String?, on: String?, into = false }

private func indent(_ depth: Int) -> CGFloat { CGFloat(min(max(depth - 1, 0), 3)) * 20 }

extension StepMove {
    func label(_ above: NewStep?) -> String {
        switch self {
        case .up: "Move up"
        case .down: "Move down"
        case .out: "Move out one level"
        case .into: "Move inside " + (above.map { $0.title.clean.isEmpty ? "the step above" : $0.title } ?? "the step above")
        }
    }
    var icon: String {
        switch self { case .up: "arrow.up"; case .down: "arrow.down"; case .out: "decrease.indent"; case .into: "increase.indent" }
    }
}

private struct ClosedStep: View {
    @Environment(Planner.self) private var model
    let draft: TemplateDraft
    let steps: [NewStep]
    let at: Int
    let fields: StepFields
    let waits: [String]
    @Binding var drag: StepDrag
    let remove: () -> Void
    var body: some View {
        let row = steps[at], main = at == 0, name = draft.title(row.id) ?? "", over = drag.on == row.id && drag.id != nil
        HStack(spacing: 0) {
            Button { draft.show(row.id) } label: {
                VStack(alignment: .leading, spacing: 3) {
                    if main { Text("Main task").font(.type(.bodySm)).foregroundStyle(Color.muted) }
                    Text(name).font(.type(steps.branchEnd(at) > at + 1 ? .titleMd : .bodyLg)).foregroundStyle(row.title.clean.isEmpty ? Color.muted : Color.ink)
                    said
                }.multilineTextAlignment(.leading).padding(.leading, 14 + indent(row.depth)).padding(.trailing, main ? 14 : 0).padding(.vertical, 8)
                    .frame(maxWidth: .infinity, minHeight: 52, alignment: .leading).contentShape(Rectangle())
            }.buttonStyle(.plain).accessibilityValue(main ? "Collapsed" : "Collapsed, Level \(row.depth)")
                .accessibilityActions {
                    ForEach(StepMove.allCases, id: \.self) { move in
                        if steps.moved(move, at) != nil { Button(move.label(steps.above(at))) { draft.move(move, row.id) } }
                    }
                    if !main { Button("Remove step", action: remove) }
                }
            // VoiceOver moves a step with the actions above.
            if !main { grip(row, name).accessibilityHidden(true) }
        }
        .background(over && drag.into ? Color.wash : .clear)
        .overlay(alignment: from < at ? .bottom : .top) {
            if over && !drag.into { Rectangle().fill(Color.blueInk).frame(height: 3).padding(.leading, 14 + indent(row.depth)) }
        }
        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height = $0 }
        .onDrop(of: [.text], delegate: StepDrop(draft: draft, row: row.id, height: height, drag: $drag))
    }
    @State private var height: CGFloat = 52
    private var from: Int { steps.firstIndex { $0.id == drag.id } ?? 0 }
    private func grip(_ row: NewStep, _ name: String) -> some View {
        Image(systemName: drag.on == row.id && drag.into ? "arrow.turn.down.right" : "line.3.horizontal").iconFont(16).foregroundStyle(drag.on == row.id ? Color.blueInk : Color.muted)
            .frame(width: 48).frame(maxHeight: .infinity).contentShape(Rectangle())
            .onDrag {
                drag = StepDrag(id: row.id)
                // Only this app may take it.
                let item = NSItemProvider()
                item.registerDataRepresentation(forTypeIdentifier: UTType.text.identifier, visibility: .ownProcess) { $0(Data(), nil); return nil }
                return item
            } preview: { Text(name).font(.type(.bodyLg)).padding(.horizontal, 14).padding(.vertical, 10).background(Color.sheet) }
    }
    @ViewBuilder private var said: some View {
        let about = [model.whenText(fields.blocks, fields.repeatRule, fields.deadline, draft.days), fields.priority == "none" ? "" : fields.priority.capitalized + " priority"]
            .filter { !$0.isEmpty }.joined(separator: " · ")
        Group {
            if !about.isEmpty {
                if fields.repeatRule == nil { LengthText(about) }
                else { Label { LengthText(about) } icon: { Image(systemName: "repeat").foregroundStyle(Color.plum) }.labelStyle(TightLabel()) }
            }
            if !waits.isEmpty { Label("Waits for " + waits.joined(separator: ", "), systemImage: "link").labelStyle(TightLabel()) }
        }.font(.type(.bodySm)).foregroundStyle(Color.muted)
    }
}

/// A step dropped on the middle of another goes inside it. Near an edge it lands next to it.
private struct StepDrop: DropDelegate {
    let draft: TemplateDraft
    let row: String
    let height: CGFloat
    @Binding var drag: StepDrag
    private func aim(_ info: DropInfo) {
        guard let id = drag.id, let from = draft.steps.firstIndex(where: { $0.id == id }), let on = draft.steps.firstIndex(where: { $0.id == row }) else { return }
        let into = on > 0 && info.location.y > height * 0.3 && info.location.y < height * 0.7
        let next = draft.steps.dropped(from, on: on, into: into) == draft.steps ? StepDrag(id: id) : StepDrag(id: id, on: row, into: into)
        if drag != next { drag = next }
    }
    func validateDrop(info: DropInfo) -> Bool { drag.id != nil }
    func dropEntered(info: DropInfo) { aim(info) }
    func dropUpdated(info: DropInfo) -> DropProposal? { aim(info); return DropProposal(operation: .move) }
    func dropExited(info: DropInfo) { if drag.on == row { drag.on = nil } }
    func performDrop(info: DropInfo) -> Bool {
        aim(info)
        defer { drag = StepDrag() }
        guard drag.on == row, let from = draft.steps.firstIndex(where: { $0.id == drag.id }), let on = draft.steps.firstIndex(where: { $0.id == row }) else { return false }
        withAnimation { draft.arrange(draft.steps.dropped(from, on: on, into: drag.into)) }
        return true
    }
}

/// One step with everything it holds, in the rows of New task.
private struct OpenStep: View {
    let draft: TemplateDraft
    let form: Creation
    let steps: [NewStep]
    let at: Int
    var focus: FocusState<CreationFocus?>.Binding
    let page: ScrollViewProxy
    let remove: () -> Void
    @State private var open: String?
    @State private var returned = false
    var body: some View {
        let row = steps[at], main = at == 0
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .top, spacing: 0) {
                VStack(alignment: .leading, spacing: 0) {
                    if main { Text("Main task").font(.type(.bodySm)).foregroundStyle(Color.muted).padding(.top, 8) }
                    TextField("Step name", text: Binding(get: { row.title }, set: { returned = $0.isReturn(after: draft.name(row.id)); draft.rename(row.id, $0) }),
                              prompt: Text(main ? draft.title(row.id) ?? "" : "Step name").foregroundStyle(Color.muted), axis: .vertical)
                        .font(.type(.titleMd)).lineLimit(1...4).submitLabel(main ? .done : .next).focused(focus, equals: .step(row.id))
                        .frame(minHeight: 48).accessibilityLabel("Step name").accessibilityIdentifier("StepName")
                        .onChange(of: row.title) { _, new in typed(new) }
                }.padding(.leading, indent(row.depth))
                Button { focus.wrappedValue = nil; draft.show(nil) } label: {
                    Image(systemName: "chevron.up").iconFont(13, weight: .semibold).foregroundStyle(Color.muted).frame(width: 44, height: 48).contentShape(Rectangle())
                }.accessibilityLabel("Close step").accessibilityValue(main ? "Expanded" : "Expanded, Level \(row.depth)")
            }
            Wrap(spacing: 4) {
                if !main {
                    ForEach(StepMove.allCases, id: \.self) { move in
                        tool(move.label(steps.above(at)), move.icon, steps.moved(move, at) != nil) { withAnimation { draft.move(move, row.id) } }
                    }
                    tool("Remove step", "trash", true, remove)
                }
                Button("Add step inside") { draft.add(at: at, inside: true) }.font(.type(.labelLg)).foregroundStyle(Color.blueInk)
                    .padding(.horizontal, main ? 0 : 12).frame(minHeight: 44).contentShape(Rectangle())
            }
            MainFields(form: form, open: $open)
            MoreFields(form: form, focus: focus)
        }.padding(.horizontal, 14).padding(.bottom, 14).background(Color.wash)
            .onChange(of: open) { _, field in
                guard let field else { return }
                if field != "Priority" { focus.wrappedValue = nil }
                Task {
                    try? await Task.sleep(for: .milliseconds(350))
                    withAnimation { page.scrollTo(field) }
                }
            }
            .task(id: draft.newest) {
                guard draft.newest == row.id else { return }
                // The row has to be on screen before it can take the keyboard.
                try? await Task.sleep(for: .milliseconds(50))
                focus.wrappedValue = .step(row.id)
                draft.newest = nil
            }
    }
    private func tool(_ label: String, _ icon: String, _ on: Bool, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon).iconFont(17).foregroundStyle(on ? Color.ink : Color.muted.opacity(0.4)).frame(width: 44, height: 44).contentShape(Rectangle())
        }.disabled(!on).accessibilityLabel(label)
    }
    /// Return starts the next step. The field has several lines for a long name, so Return reaches it as a line break.
    private func typed(_ new: String) {
        guard new.contains(where: \.isNewline) else { return }
        let line = returned ? new.filter { !$0.isNewline } : new.oneLine
        draft.rename(steps[at].id, line)
        guard returned else { return }
        returned = false
        if at == 0 { focus.wrappedValue = nil } else if !line.clean.isEmpty { draft.add(at: at, inside: false) }
    }
}
