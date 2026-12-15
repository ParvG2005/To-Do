import SwiftUI

extension String {
    var clean: String { trimmingCharacters(in:.whitespacesAndNewlines) }
    var wordsByComma: [String] { components(separatedBy:",").map(\.clean).filter { !$0.isEmpty } }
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
        if let current = due {
            DatePicker("Date",selection:Binding(get:{ current.localDate },set:{ due = Dates.due($0,timed:current.time != nil) }),displayedComponents:.date)
            Toggle("Set a time",isOn:Binding(get:{ current.time != nil },set:{ timed in
                let cal = Calendar.current
                let target = cal.date(bySettingHour:cal.component(.hour,from:model.now),minute:cal.component(.minute,from:model.now),second:0,of:current.localDate) ?? current.localDate
                due = Dates.due(target,timed:timed)
            }))
            if current.time != nil {
                DatePicker("Time",selection:Binding(get:{ current.localDate },set:{ due = Dates.due($0,timed:true) }),displayedComponents:.hourAndMinute)
                    .environment(\.locale,model.state.settings.timeFormat == "system" ? .current : Locale(identifier:model.state.settings.timeFormat == "24" ? "en_GB":"en_US"))
            }
        }
    }
}
struct CaptureSheet: View {
    @Environment(Planner.self) var model
    @Environment(\.dismiss) var dismiss
    @FocusState private var focused: Bool
    @State private var title = ""
    @State private var list: String?
    @State private var tags = ""
    @State private var priority = "none"
    @State private var steps = ""
    @State private var notes = ""
    @State private var links = ""
    @State private var manual: Due?
    @State private var ignoreDate = false
    @State private var expanded = false
    @State private var matched = false
    @State private var parsed = CaptureResult(title:"",deadline:nil,suggestions:[])
    @State private var detent = PresentationDetent.height(320)
    let parent: String?
    let mic: Bool
    init(list:String?,parent:String?,mic:Bool) {
        _list = State(initialValue:list)
        self.parent = parent
        self.mic = mic
    }
    var due: Due? { ignoreDate ? manual : parsed.deadline ?? manual }
    var actualTitle: String { ignoreDate || parsed.deadline == nil ? title.clean : parsed.title.clean }
    var body: some View {
        VStack(spacing:12) {
            HStack {
                Button("Cancel") { dismiss() }
                Spacer()
                Text(parent == nil ? "New task" : "New step").font(.bodyText(18,bold:true))
                Spacer()
                Button("Add") { save() }.disabled(actualTitle.isEmpty)
                    .foregroundStyle(.white).padding(.horizontal,17).frame(minHeight:40)
                    .background(Color.action.opacity(actualTitle.isEmpty ? 0.5 : 1),in:Capsule())
            }
            ScrollView {
                VStack(alignment:.leading,spacing:14) {
                    HStack {
                        TextField("What needs doing?",text:$title,axis:.vertical).lineLimit(1...4).font(.bodyText(19))
                            .focused($focused).accessibilityIdentifier("TaskTitle")
                            .onChange(of:title) {
                                parsed = model.parse(title)
                                if !matched && manual == nil { ignoreDate = false }
                            }
                        if model.speech.isAvailable {
                            Button { listen() } label: { Image(systemName:model.speech.isListening ? "stop.circle.fill" : "mic").frame(width:44,height:44) }.accessibilityLabel("Dictate")
                        }
                    }.frame(minHeight:44)
                    if let message = model.speech.message { Text(message).font(.bodyText(13)).foregroundStyle(Color.signal) }
                    if let due {
                        Button { manual = nil; ignoreDate = true } label: {
                            HStack { Image(systemName:"calendar"); Text(due.label(model.now,model.state.settings.timeFormat)); Image(systemName:"xmark") }.chip(active:true)
                        }.accessibilityLabel("Remove parsed date")
                    }
                    if !matched && !parsed.suggestions.isEmpty {
                        ScrollView(.horizontal,showsIndicators:false) {
                            HStack {
                                ForEach(parsed.suggestions) { preset in
                                    Button { apply(preset) } label: {
                                        VStack(alignment:.leading) {
                                            Text(preset.name).font(.bodyText(15,bold:true))
                                            if let label = model.state.folder(preset.listId)?.name ?? preset.tags.first { Text(label).font(.bodyText(12)) }
                                        }.chip(active:preset.id == parsed.suggestions.first?.id)
                                    }
                                }
                            }
                        }
                    }
                    Divider()
                    ScrollView(.horizontal,showsIndicators:false) {
                        HStack(spacing:18) {
                            if parent == nil {
                                Menu { DestinationPicker(selection:$list) } label: { Label(model.state.folder(list)?.name ?? "Inbox",systemImage:"tray") }
                            }
                            Menu { PriorityPicker(value:$priority) } label: { Label(priority == "none" ? "Priority":priority.capitalized,systemImage:"flag") }
                            Button { expand() } label: { Label("Details",systemImage:"slider.horizontal.3") }
                        }.foregroundStyle(Color.ink).frame(minHeight:44)
                    }
                    if expanded {
                        VStack(spacing:14) {
                            DeadlineControls(due:Binding(get:{ due },set:{ manual = $0; ignoreDate = true }))
                            Divider()
                            TextField("Tags, separated by commas",text:$tags)
                            Divider()
                            TextField("Steps, one per line",text:$steps,axis:.vertical).lineLimit(2...8)
                            Divider()
                            TextField("Notes",text:$notes,axis:.vertical).lineLimit(2...8)
                            Divider()
                            TextField("Links, one per line",text:$links,axis:.vertical).textInputAutocapitalization(.never).autocorrectionDisabled()
                        }.padding().surface()
                    } else {
                        Text("Try “Book train tickets tomorrow 3pm”").font(.bodyText(13)).foregroundStyle(Color.muted)
                    }
                }
            }.scrollDismissesKeyboard(.interactively)
        }.padding(.horizontal,20).padding(.top,24)
        .presentationDetents([.height(320),.large],selection:$detent)
        .interactiveDismissDisabled(!title.isEmpty || expanded)
        .onAppear { if mic { listen() } else { focused = true } }
        .onDisappear { model.speech.stop() }
    }
    func expand() {
        focused = false
        detent = .large
        expanded = true
    }
    func listen() {
        if model.speech.isListening { model.speech.stop(); return }
        let prefix = title.clean
        Task { await model.speech.start { text in title = prefix.isEmpty ? text : prefix + " " + text } }
    }
    func apply(_ preset: Suggestion) {
        matched = true
        manual = due
        ignoreDate = true
        title = preset.name
        priority = preset.priority
        if parent == nil, let saved = preset.listId { list = saved }
        steps = preset.steps.joined(separator:"\n")
        tags = preset.tags.joined(separator:", ")
        expand()
    }
    func save() {
        guard !actualTitle.isEmpty else { return }
        var fields: [String:Any] = ["title":actualTitle,"tags":tags.wordsByComma,"priority":priority,"steps":steps.nonemptyLines,"notes":notes.clean,"links":links.nonemptyLines]
        fields["deadline"] = due?.fields
        fields["listId"] = list
        fields["parentId"] = parent
        if model.send("createTask",fields,toast:"Task added") { dismiss() }
    }
}
struct EditorForm<Content: View>: View {
    @Environment(\.dismiss) var dismiss
    var title: String
    var enabled: Bool
    var save: () -> Bool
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
        }
    }
}
struct FolderEditor: View {
    @Environment(Planner.self) var model
    var id: String?
    @State private var name = ""
    @State private var isPrivate = false
    @State private var color = "blue"
    var body: some View {
        EditorForm(title:id == nil ? "New list" : "Edit list",enabled:!name.clean.isEmpty,save:save) {
            TextField("List name",text:$name)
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
    func save() -> Bool {
        var args: [String:Any] = ["name":name.clean,"color":color,"isPrivate":isPrivate]
        args["id"] = id
        return model.send(id == nil ? "createList":"editList",args)
    }
}
struct EditItemSheet: View {
    @Environment(Planner.self) var model
    var item: Item
    @State private var title = ""
    @State private var notes = ""
    @State private var links = ""
    @State private var tags = ""
    @State private var priority = "none"
    @State private var due: Due?
    var body: some View {
        EditorForm(title:"Edit task",enabled:!title.clean.isEmpty,save:save) {
            TextField("Title",text:$title,axis:.vertical)
            PriorityPicker(value:$priority)
            Section { DeadlineControls(due:$due) }
            Section("Tags") { TextField("Separate with commas",text:$tags) }
            Section("Notes") { TextField("Add notes",text:$notes,axis:.vertical).lineLimit(3...10) }
            Section("Links") { TextField("One link per line",text:$links,axis:.vertical).textInputAutocapitalization(.never).autocorrectionDisabled() }
        }.onAppear {
            title = item.title; tags = item.tags.joined(separator:", "); links = item.links.joined(separator:"\n")
            notes = item.notes; priority = item.priority; due = item.deadline
        }
    }
    func save() -> Bool {
        var args:[String:Any] = ["id":item.id,"title":title.clean,"notes":notes,"priority":priority,"tags":tags.wordsByComma,"links":links.nonemptyLines,"clearDeadline":due == nil]
        args["deadline"] = due?.fields
        return model.send("editTask",args)
    }
}
