import SwiftUI

extension String {
    var clean: String { trimmingCharacters(in:.whitespacesAndNewlines) }
    var wordsByComma: [String] { components(separatedBy:",").map(\.clean).filter { !$0.isEmpty } }
    /// Pasted lines as one, for a name.
    var oneLine: String { contains(where: \.isNewline) ? replacing(/[ \t]*\R+[ \t]*/, with: " ").clean : self }
    /// Whether this is `old` after Return was pressed in a field of several lines, not text that came with line breaks.
    /// Ask it in the setter of the field's binding: `onChange` may see the last letter and Return as one change.
    func isReturn(after old: String) -> Bool {
        contains(where: \.isNewline) && filter { !$0.isNewline } == old.filter { !$0.isNewline }
    }
    var nonemptyLines: [String] { components(separatedBy:.newlines).map(\.clean).filter { !$0.isEmpty } }
}
struct DestinationPicker: View {
    @Environment(Planner.self) var model
    @Binding var selection: String?
    var body: some View {
        Picker("List",selection:$selection) {
            Text("Inbox").tag(nil as String?)
            ForEach(model.state.folders.filter { !$0.isPrivate || model.state.unlocked }) { folder in
                Text(folder.name).tag(Optional(folder.id))
            }
        }
    }
}
struct OpenSettingsButton: View {
    var body: some View {
        Button("Open Settings") { if let url = URL(string:UIApplication.openSettingsURLString) { UIApplication.shared.open(url) } }
            .font(.bodyText(14,bold:true)).frame(minHeight:44)
    }
}
struct PriorityPicker: View {
    @Binding var value: String
    var body: some View {
        Picker("Priority",selection:$value) {
            ForEach(["none","low","medium","high"],id:\.self) { Text($0.capitalized).tag($0) }
        }
    }
}
struct DeadlineControls: View {
    @Binding var due: Due?
    @Environment(Planner.self) var model
    var body: some View {
        Toggle("Deadline",isOn:Binding(get:{ due != nil },set:{ due = $0 ? Dates.due(model.now,timed:false) : nil }))
        if due != nil { DeadlineFields(due:$due) }
    }
}
/// The deadline of one task. A repeating one asks which of its dates to change, starting with the one it was opened on.
struct DeadlineEditor: View {
    @Environment(Planner.self) var model
    @Environment(\.dismiss) var dismiss
    let id: String
    var occurrence: String?
    @State private var due: Due?
    @State private var first: DeadlineState?
    @State private var scope = "one"
    private var item: Item? { model.state.item(id) }
    private var date: String? { item?.repeatRule == nil ? nil : first?.occurrenceId ?? occurrence }
    var body: some View {
        EditorForm(title:"Deadline",enabled:due != nil,save:{ save(due) },changed:first?.deadline != nil && due != first?.deadline,isPrivate:!model.state.isPublic([id])) {
            Section {
                VStack(alignment:.leading,spacing:4) {
                    Text(item?.title ?? "").font(.type(.titleMd))
                    if let rule = item?.repeatRule { Label(model.label(rule),systemImage:"repeat").font(.type(.bodySm)).foregroundStyle(Color.muted) }
                }
            }
            Section {
                DeadlineFields(due:$due)
                ForEach(blocks.filter { block in due.map { block.end > $0.closes } == true }) { LateWork(block:$0,due:due) }
            }
            if let date {
                Section("Change") {
                    choice("one","Only " + (date.components(separatedBy:"@").last?.prefix(10).description.planDate?.label("EEE d MMM") ?? "this date"))
                    choice("future","This and future dates")
                    choice("all","All dates")
                }
            }
            if first?.deadline != nil {
                Button("Remove deadline",role:.destructive) { if save(nil) { dismiss() } }.foregroundStyle(Color.signal)
            }
        }.onAppear {
            guard first == nil else { return }
            first = model.deadline(id,occurrence:occurrence)
            due = first?.deadline ?? Dates.due(model.now,timed:false)
        }
    }
    private var blocks: [WorkBlock] { date.map { model.blocks(id,occurrence:$0) } ?? item?.blocks ?? [] }
    private func choice(_ value:String,_ label:String) -> some View {
        Button { scope = value } label: {
            HStack {
                Text(label).foregroundStyle(Color.ink)
                Spacer()
                if scope == value { Image(systemName:"checkmark").foregroundStyle(Color.blueInk) }
            }.frame(minHeight:44).contentShape(Rectangle())
        }.accessibilityLabel(label).accessibilityAddTraits(scope == value ? .isSelected : [])
    }
    private func save(_ value:Due?) -> Bool { model.setDeadline(id,value,occurrence:date,scope:date == nil ? "all" : scope) }
}
/// The day and time of a deadline that is set.
struct DeadlineFields: View {
    @Binding var due: Due?
    @Environment(Planner.self) var model
    @Environment(\.dynamicTypeSize) private var textSize
    @State var picking = false
    @State private var measured: String?
    var body: some View {
        if let current = due {
            if textSize.isAccessibilitySize {
                VStack(alignment:.leading,spacing:8) { date(current); time(current) }.frame(maxWidth:.infinity,alignment:.leading)
            } else {
                HStack { date(current); Spacer(minLength:12); time(current) }
            }
            if current.time != nil {
                if picking {
                    DatePicker("Time",selection:Binding(get:{ current.localDate },set:{ due = Dates.due($0,timed:true) }),displayedComponents:.hourAndMinute)
                        .datePickerStyle(.wheel).labelsHidden().frame(maxWidth:.infinity).clockFormat(model.state.settings.timeFormat)
                }
                Button("Back to end of day") { due = Dates.due(current.localDate,timed:false); picking = false }
                    .listRowSeparator(.hidden,edges:.top).buttonStyle(.borderless).foregroundStyle(Color.blueInk).frame(maxWidth:.infinity,minHeight:44,alignment:.trailing)
            }
        }
    }
    private func date(_ current:Due) -> some View {
        DatePicker("Deadline date",selection:Binding(get:{ measured == current.date ? current.localDate : current.localDate.addingTimeInterval(1) },set:{ due = Dates.due($0,timed:current.time != nil) }),displayedComponents:.date)
            .labelsHidden().fixedSize()
            // The compact picker measures itself before it has its date and then keeps that width,
            // which would leave a shorter day indented. One change after it shows measures it again.
            .task(id:current.date) { try? await Task.sleep(for:.milliseconds(50)); measured = current.date }
    }
    /// A deadline ends with its day until a time is picked.
    private func time(_ current:Due) -> some View {
        Button {
            if current.time == nil { due = Dates.due(Due.firstTime(on:current.localDate,now:model.now),timed:true); picking = true }
            else { picking.toggle() }
        } label: {
            Text(current.time == nil ? "End of day" : Dates.clock(current.localDate,model.state.settings.timeFormat)).monospacedDigit().fixedSize()
                .foregroundStyle(picking ? Color.blueInk : Color.ink).padding(.horizontal,12).frame(minHeight:36)
                .background(Color.tray,in:Capsule()).frame(minHeight:44).contentShape(Rectangle())
        }.buttonStyle(.borderless).accessibilityLabel("Deadline time")
            .accessibilityValue(current.time == nil ? "End of day" : Dates.clock(current.localDate,model.state.settings.timeFormat))
    }
}
struct EditorForm<Content: View>: View {
    @Environment(\.dismiss) var dismiss
    var title: String
    var enabled: Bool
    var save: () -> Bool
    var changed = false
    var isPrivate = true
    @ViewBuilder var content: () -> Content
    var body: some View {
        NavigationStack {
            Form { content() }
                .scrollContentBackground(.hidden).background(Color.paper)
                .navigationTitle(title).navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement:.cancellationAction) { Button("Cancel") { dismiss() } }
                    ToolbarItem(placement:.confirmationAction) { Button("Save") { if save() { dismiss() } }.disabled(!enabled) }
                }
        }.draft(changed,isPrivate:isPrivate)
    }
}
struct FolderEditor: View {
    @Environment(Planner.self) var model
    var id: String?
    /// Called with the new list's ID, for a form that files into it.
    var created: (String) -> Void = { _ in }
    @State private var name = ""
    @State private var isPrivate = false
    @State private var color = "blue"
    @FocusState private var naming: Bool
    var body: some View {
        EditorForm(title:id == nil ? "New list" : "Edit list",enabled:!name.clean.isEmpty,save:save,changed:changed,isPrivate:isPrivate || model.state.folder(id)?.isPrivate == true) {
            Section("Name") { TextField("List name",text:$name).focused($naming).onAppear { naming = id == nil } }
            Picker("Colour",selection:$color) {
                ForEach(["blue","moss","plum","slate"],id:\.self) { Text($0.capitalized).tag($0) }
            }
            Toggle("Private",isOn:Binding(get:{isPrivate},set:{ requested in
                if requested { Task { isPrivate = await model.unlock() } }
                else { isPrivate = false }
            })).disabled(!model.lock.canUsePrivate)
            if !model.lock.canUsePrivate { Text("Set a device passcode to use Private.").foregroundStyle(Color.muted) }
        }.onAppear {
            if let current = model.state.folder(id) { name = current.name; color = current.color; isPrivate = current.isPrivate }
        }
    }
    private var changed: Bool {
        let old = model.state.folder(id)
        return name != (old?.name ?? "") || color != (old?.color ?? "blue") || isPrivate != (old?.isPrivate ?? false)
    }
    func save() -> Bool {
        var args: [String:Any] = ["name":name.clean,"color":color,"isPrivate":isPrivate]
        args["id"] = id
        let known = Set(model.state.lists.map(\.id))
        guard model.send(id == nil ? "createList":"editList",args) else { return false }
        if id == nil, let new = model.state.lists.first(where:{ !known.contains($0.id) }) { created(new.id) }
        return true
    }
}
struct EditItemSheet: View {
    @Environment(Planner.self) var model
    @Environment(\.dismiss) var dismiss
    var item: Item
    @State private var title = ""
    @State private var notes = ""
    @State private var links = ""
    @State private var tags = ""
    @State private var priority = "none"
    @State private var due: Due?
    /// For a repeating task, the deadline of its next date.
    @State private var firstDue: Due?
    @State private var work: WorkBlock?
    @State private var firstWork: WorkBlock?
    @State private var scope = false
    var body: some View {
        EditorForm(title:"Edit task",enabled:!title.clean.isEmpty && work?.durationMin != 0,save:save,changed:changed,isPrivate:!model.state.isPublic([item.id])) {
            TextField("Title",text:$title,axis:.vertical)
            PriorityPicker(value:$priority)
            if model.state.repeatingParent(item.id) == nil {
                Section { DeadlineControls(due:$due) }
                Section { WorkControls(block:$work,due:due) } footer: {
                    if item.blocks.count > 1 { Text("This task has \(item.blocks.count) work blocks. Open it to change the others.") }
                }
            }
            Section("Tags") { TextField("Separate with commas",text:$tags) }
            Section("Notes") { TextField("Add notes",text:$notes,axis:.vertical).lineLimit(3...10) }
            Section("Links") { TextField("One link per line",text:$links,axis:.vertical).textInputAutocapitalization(.never).autocorrectionDisabled() }
        }.onAppear {
            title = item.title; tags = item.tags.joined(separator:", "); links = item.links.joined(separator:"\n")
            notes = item.notes; priority = item.priority
            firstDue = model.deadline(item.id)?.deadline; due = firstDue
            firstWork = item.work(at:model.now); work = firstWork
        }
        .confirmationDialog("Change repeating task",isPresented:$scope,titleVisibility:.visible) {
            Button("This one") { if commit("one") { dismiss() } }
            Button("This and future") { if commit("future") { dismiss() } }
            Button("All") { if commit("all") { dismiss() } }
            Button("Cancel",role:.cancel) {}
        } message: { Text("Which dates should the new \(work == firstWork ? "deadline" : due == firstDue ? "work time" : "deadline and work time") apply to?") }
    }
    private var changed: Bool {
        title != item.title || notes != item.notes || priority != item.priority || due != firstDue || work != firstWork ||
            tags != item.tags.joined(separator:", ") || links != item.links.joined(separator:"\n")
    }
    func save() -> Bool {
        if item.nextOccurrenceId != nil, due != firstDue || work != firstWork && firstWork != nil { scope = true; return false }
        return commit("all")
    }
    func commit(_ scope:String) -> Bool {
        var args:[String:Any] = ["id":item.id,"title":title.clean,"notes":notes,"priority":priority,"tags":tags.wordsByComma,"links":links.nonemptyLines]
        let own = item.nextOccurrenceId != nil
        if due != firstDue && !own {
            args["clearDeadline"] = due == nil
            args["deadline"] = due?.fields
        }
        guard model.send("editTask",args) else { return false }
        if due != firstDue && own && !model.setDeadline(item.id,due,occurrence:item.nextOccurrenceId,scope:scope) { return false }
        guard work != firstWork else { return true }
        guard let old = firstWork else { return work.map { model.send("scheduleBlocks",["ids":[item.id],"block":$0.payload],toast:"Work scheduled") } ?? true }
        var change:[String:Any] = ["id":item.id,"scope":scope]
        change["occurrenceId"] = item.nextOccurrenceId
        if let work { change["block"] = work.payload } else { change["blockId"] = old.id }
        return model.send(work == nil ? "deleteBlock" : "editBlock",change,toast:work == nil ? "Block removed" : "Block updated")
    }
}
