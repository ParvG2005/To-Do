import SwiftUI

struct DetailScreen: View {
    @Environment(Planner.self) var model
    let id: String
    @State private var replace = false
    var body: some View {
        if let item = model.state.item(id) {
            ScrollView {
                VStack(alignment:.leading,spacing:18) {
                    HStack {
                        NavBack(title:"Back")
                        Spacer()
                        if !model.isArchived {
                            Button("Edit") { model.modal = .edit(item) }
                            Menu {
                                Button("Move or nest",systemImage:"folder") { model.modal = .move([id]) }
                                Button("Save as template",systemImage:"doc.on.doc") { model.send("saveTemplate",["id":id],toast:"Template saved") }
                                if model.state.folder(item.listId)?.isPrivate != true {
                                    Button("Save as preset",systemImage:"bookmark") {
                                        if !model.send("savePreset",["id":id],toast:"Preset saved"), model.error == "Confirm replacement" {
                                            model.error = nil; replace = true
                                        }
                                    }
                                }
                                HistoryButtons()
                                Button("Delete",systemImage:"trash",role:.destructive) {
                                    model.send("deleteTasks",["ids":[id]],toast:"Task deleted")
                                }
                            } label: { Image(systemName:"ellipsis").frame(width:44,height:44) }.accessibilityLabel("Task menu")
                        }
                    }
                    HStack(alignment:.top) {
                        Button {
                            // A repeating task completes its next occurrence (as on Android); the series stays open.
                            if item.repeatRule != nil, let next = item.nextOccurrenceId {
                                model.toggle([id],complete:true,occurrence:next,toast:"Occurrence completed")
                            } else { model.toggle([id],complete:!item.done) }
                        } label: {
                            Image(systemName:item.done ? "checkmark.circle.fill":"circle").font(.title).foregroundStyle(item.done ? Color.moss:Color.blueInk).frame(width:44,height:44)
                        }.accessibilityLabel(item.done ? "Reopen":"Complete").disabled(model.isArchived)
                            .background { TaskKeyResponder { model.keyboardComplete() } }
                        Text(item.title).font(.head(28)).strikethrough(item.done).padding(.top,4)
                    }
                    HStack {
                        Text(model.state.folder(item.listId)?.name ?? "Inbox").chip()
                        if item.priority != "none" { PriorityBars(value:item.priority); Text(item.priority.capitalized) }
                    }
                    if !item.tags.isEmpty { Text(item.tags.map {"#" + $0}.joined(separator:"   ")).foregroundStyle(Color.muted) }
                    if model.state.repeatingParent(id) != nil {
                        Label("The repeating task sets the dates of its steps.",systemImage:"repeat").font(.bodyText(14)).foregroundStyle(Color.muted)
                    } else {
                        Text("Deadline").sectionLabel()
                        // A repeating task shows the deadline of its next date.
                        let state = model.deadline(id)
                        Button { model.modal = .deadline([id],occurrence:state?.occurrenceId) } label: {
                            HStack {
                                Image(systemName:"flag")
                                VStack(alignment:.leading,spacing:4) {
                                    Text(state?.deadline?.label(model.now,model.state.settings.timeFormat) ?? "Set deadline")
                                    if state?.overdue == true { Text("Overdue").font(.type(.labelLg)).foregroundStyle(Color.signal) }
                                    else if state?.dueSoon == true { Text("Due soon").font(.type(.labelLg)).foregroundStyle(Color.ink) }
                                }.multilineTextAlignment(.leading)
                                Spacer()
                                if !model.isArchived { Image(systemName:"chevron.right") }
                            }.padding().surface()
                        }.disabled(model.isArchived).accessibilityLabel("Deadline")
                            .accessibilityValue([state?.deadline?.label(model.now,model.state.settings.timeFormat) ?? "None",
                                                 state?.overdue == true ? "Overdue" : state?.dueSoon == true ? "Due soon" : nil].compactMap(\.self).joined(separator:", "))
                    }
                    TaskPlanning(item:item)
                    TrackerTaskLink(taskId:id)
                    let children = model.state.children(id)
                    if !children.isEmpty {
                        Text("Steps · \(item.completed) of \(item.total)").sectionLabel()
                        TaskGroup(items:children,nested:true)
                    }
                    if !model.isArchived {
                        Button { model.modal = .capture(item.listId,item.id,false) } label: { Label("Add step",systemImage:"plus").frame(minHeight:44) }
                    }
                    if !item.notes.isEmpty {
                        Text("Notes").sectionLabel()
                        Text(item.notes).textSelection(.enabled).frame(maxWidth:.infinity,alignment:.leading).padding().surface()
                    }
                    ForEach(item.links,id:\.self) { link in
                        if let url = URL(string:link), ["https","http"].contains(url.scheme?.lowercased()) {
                            Link(destination:url) { Label(link,systemImage:"link") }
                        } else { Text(link).textSelection(.enabled) }
                    }
                    let events = model.history(item)
                    if !events.isEmpty {
                        DisclosureGroup("History") {
                            ForEach(Array(events.enumerated()),id:\.offset) { _, value in
                                HStack(alignment:.firstTextBaseline) {
                                    Text(value.text)
                                    Spacer(minLength:12)
                                    Text({ let d = Date(timeIntervalSince1970:Double(value.at)/1000); return d.label("d MMM") + " " + Dates.clock(d, model.state.settings.timeFormat) }())
                                }.font(.bodyText(14)).padding(.vertical,6)
                            }
                        }
                    }
                }.padding(20)
            }.background(Color.paper)
            .confirmationDialog("Replace the existing preset?",isPresented:$replace,titleVisibility:.visible) {
                Button("Replace") { model.send("savePreset",["id":id,"confirmed":true],toast:"Preset updated") }
            }
        } else { MissingRecord() }
    }
}

struct ActionSheetContent: View {
    @Environment(Planner.self) var model
    /// A repeating task's deadline opens at full height, so the dates to change show without scrolling.
    private var asksDates: Bool {
        guard case .deadline(let ids,_) = modal, ids.count == 1 else { return false }
        return model.state.item(ids[0])?.repeatRule != nil
    }
    @Environment(\.dismiss) var dismiss
    let modal: Modal
    @State private var list: String?
    @State private var parent: String?
    @State private var due: Due?
    @State private var firstDue: Due?
    @State private var anchor: Date?
    @State private var tags = ""
    @State private var query = ""
    @State private var newList = false
    @State private var suggested = [Planner.ListSuggestion]()
    var body: some View {
        Group {
            switch modal {
            case .deadline(let ids,let occurrence) where ids.count == 1:
                DeadlineEditor(id:ids[0],occurrence:occurrence)
            case .deadline(let ids,_):
                EditorForm(title:"Deadline",enabled:true,save:{
                    var fields:[String:Any] = ["ids":ids]
                    fields["deadline"] = due?.fields
                    return model.send("scheduleTasks",fields,toast:due == nil ? "Deadline cleared":"Deadline updated")
                },changed:firstDue != nil && due != firstDue,isPrivate:!model.state.isPublic(ids)) { DeadlineControls(due:$due) }
                .onAppear {
                    due = Dates.due(model.now,timed:false)
                    firstDue = due
                }
            case .tags(let ids):
                EditorForm(title:"Add tags",enabled:!tags.wordsByComma.isEmpty,save:{
                    model.send("tagTasks",["ids":ids,"tags":tags.wordsByComma],toast:"Tags added")
                },changed:!tags.clean.isEmpty,isPrivate:!model.state.isPublic(ids)) { TextField("Separate with commas",text:$tags) }
            case .move(let ids):
                // Save only when something would change: saving the current list and parent as-is did nothing.
                let moves = ids.contains { id in model.state.item(id).map { $0.listId != list || $0.parentId != parent } ?? false }
                // The suggestions name lists too, so a Private one among them makes this draft Private.
                let shown = [list] + suggested.map { Optional($0.id) }
                EditorForm(title:"File or nest",enabled:moves,save:{
                    var fields:[String:Any] = ["ids":ids]
                    fields["listId"] = list
                    fields["parentId"] = parent
                    return model.send("moveTasks",fields,toast:"Tasks moved")
                },changed:moves,isPrivate:!model.state.isPublic(ids) || !shown.allSatisfy(model.state.isPublicList)) {
                    if !suggested.isEmpty {
                        Section("Suggested") {
                            ForEach(suggested) { option in
                                Button { list = option.id } label: {
                                    HStack {
                                        Image(systemName:"folder").foregroundStyle(Color.muted).accessibilityHidden(true)
                                        Text(option.name).foregroundStyle(Color.ink)
                                        Spacer()
                                        if list == option.id { Image(systemName:"checkmark").foregroundStyle(Color.blueInk) }
                                    }.frame(minHeight:44).contentShape(Rectangle())
                                }.accessibilityAddTraits(list == option.id ? .isSelected : [])
                            }
                        }
                    }
                    // A parent from another list can't stay; the one set on open (same list) must survive.
                    DestinationPicker(selection:$list).onChange(of:list) { if let p = parent, model.state.item(p)?.listId != list { parent = nil } }
                    Button("New list") { newList = true }
                    Picker("Parent task",selection:$parent) {
                        Text("Top level").tag(nil as String?)
                        ForEach(model.state.visible.filter { $0.listId == list && !ids.contains($0.id) }) { item in
                            Text(item.title).tag(Optional(item.id))
                        }
                    }
                    if model.state.folders.contains(where: { $0.isPrivate }) && !model.state.unlocked {
                        Button("Unlock private lists") { Task { await model.unlock() } }
                    }
                }.sheet(isPresented:$newList) { FolderEditor(id:nil) { list = $0 } }
                .onAppear {
                    let first = ids.first.flatMap { model.state.item($0) }
                    list = first?.listId
                    parent = ids.count == 1 ? first?.parentId : nil
                    // Suggestions only make sense for one task; several selected tasks rarely share a destination.
                    suggested = ids.count == 1 ? model.suggestLists(ids[0]) : []
                }
            case .pickTemplate:
                NavigationStack {
                    List(model.state.visible.filter { query.isEmpty || $0.title.localizedStandardContains(query) }) { item in
                        Button(item.title) {
                            if model.send("saveTemplate",["id":item.id],toast:"Template saved") { dismiss() }
                        }
                    }.searchable(text:$query).navigationTitle("Choose a task")
                        .toolbar { Button("Cancel") { dismiss() } }
                }
            case .template(let recipe):
                EditorForm(title:"Use template",enabled:true,save:{
                    var fields:[String:Any] = ["id":recipe.id,"anchor":Dates.day(anchor ?? model.now)]
                    fields["listId"] = list
                    if model.send("applyTemplate",fields,toast:"Template applied") {
                        if let list { model.tab = .lists; model.path = [.folder(list)] }
                        else { model.tab = .inbox; model.path = [] }
                        return true
                    }
                    return false
                },changed:list != nil || anchor != nil,isPrivate:true) {
                    Text(recipe.name).font(.head(24))
                    DestinationPicker(selection:$list)
                    Button("New list") { newList = true }
                    DatePicker("Anchor date",selection:Binding(get:{ anchor ?? model.now },set:{anchor = $0}),displayedComponents:.date)
                    Text("Deadlines move with this date. Each step starts unchecked.").font(.bodyText(14)).foregroundStyle(Color.muted)
                }.sheet(isPresented:$newList) { FolderEditor(id:nil) { list = $0 } }
            default: EmptyView()
            }
        }.presentationDetents(asksDates ? [.large] : [.medium,.large])
    }
}
