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
    @Environment(\.dynamicTypeSize) private var textSize
    @State var picking = false
    @State private var measured: String?
    var body: some View {
        Toggle("Deadline",isOn:Binding(get:{ due != nil },set:{ due = $0 ? Dates.due(model.now,timed:false) : nil; picking = false }))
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
                    .buttonStyle(.borderless).foregroundStyle(Color.blueInk).frame(maxWidth:.infinity,minHeight:44,alignment:.trailing)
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
struct CaptureSheet: View {
    @Environment(Planner.self) var model
    @Environment(\.dismiss) var dismiss
    @Environment(\.verticalSizeClass) private var heightClass
    @Environment(\.scenePhase) private var phase
    @FocusState private var focused: Bool
    @State private var resumeTitleFocus = false
    @State private var submitting = false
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
    @State private var suggestionId: String?
    @State private var customAlerts: [TaskReminder]?
    private var captureAlerts: [TaskReminder] {
        (customAlerts ?? parsed.alerts).anchored(work:planBlock != nil,deadline:due != nil,repeats:planRule != nil)
    }
    @State private var prerequisites = ""
    @State private var block: WorkBlock?
    @State private var rule: RepeatRule?
    @State private var showingRepeat = false
    @State private var newList = false
    @State private var previousTitle = ""
    @State private var previousList: String?
    @State private var manualPlan = false
    @State private var parsed = CaptureResult(title:"",deadline:nil,suggestions:[])
    /// The title and list `parsed` was computed for. Parsing runs in the shared core on the main thread
    /// (parser, saved-preset query, suggestion ranking), so it is coalesced while typing instead of
    /// blocking every keystroke; save and apply re-parse synchronously when it is stale.
    @State private var parsedInput = ParseInput(text:"",list:nil)
    struct ParseInput: Equatable { var text: String; var list: String? }
    @State private var detent = PresentationDetent.height(320)
    let parent: String?
    let mic: Bool
    init(list:String?,parent:String?,mic:Bool) {
        _list = State(initialValue:list)
        _parsedInput = State(initialValue:ParseInput(text:"",list:list))
        self.parent = parent
        self.mic = mic
    }
    var due: Due? { ignoreDate ? manual : parsed.deadline ?? manual }
    var actualTitle: String { ignoreDate && !manualPlan && parsed.block == nil && parsed.repeatRule == nil ? title.clean : parsed.title.clean }
    /// While a parse is pending, the raw text decides; save() re-parses before it reads the title.
    var canAdd: Bool { parsedInput.text == title ? !actualTitle.isEmpty : !title.clean.isEmpty }
    var planBlock:WorkBlock? { manualPlan ? block : parsed.block }
    var planRule:RepeatRule? { manualPlan ? rule : parsed.repeatRule }
    /// Prerequisite lines that would not become a link.
    var unmatched:[String] { model.state.unmatchedPrerequisites(prerequisites.nonemptyLines,parent:parent) }
    var isPrivate:Bool { parent.map { !model.state.isPublic([$0]) } ?? !model.state.isPublicList(list) }
    func editPlan() { if !manualPlan { block = parsed.block; rule = parsed.repeatRule; manualPlan = true } }
    var body: some View {
        VStack(spacing:12) {
            HStack {
                Button("Cancel") { dismiss() }
                Spacer()
                Text(parent == nil ? "New task" : "New step").font(.bodyText(18,bold:true))
                Spacer()
                Button("Add") { save() }.disabled(!canAdd || submitting)
                    .foregroundStyle(.white).padding(.horizontal,17).frame(minHeight:40)
                    .background(Color.action.opacity(canAdd ? 1 : 0.5),in:Capsule())
            }
            ScrollView {
                VStack(alignment:.leading,spacing:14) {
                    HStack {
                        TextField("What needs doing?",text:$title,axis:.vertical).lineLimit(1...4).font(.bodyText(19))
                            .focused($focused).accessibilityIdentifier("TaskTitle")
                            .onChange(of:title) {
                                if !matched { customAlerts = nil }
                                if !matched && manual == nil { ignoreDate = false }
                            }
                        if model.speech.isAvailable {
                            Button { listen() } label: { Image(systemName:model.speech.isListening ? "stop.circle.fill" : "mic").frame(width:44,height:44) }.accessibilityLabel("Dictate")
                        }
                    }.frame(minHeight:44)
                    if let message = model.speech.message { Text(message).font(.bodyText(13)).foregroundStyle(Color.signal) }
                    if model.speech.denied { OpenSettingsButton() }
                    if let planRule {
                        Button { editPlan(); rule = nil } label: { Label(planRule.description,systemImage:"xmark.circle").chip(active:true) }
                    }
                    ForEach(Array(captureAlerts.enumerated()), id: \.offset) { index, value in
                        Button {
                            var edited = captureAlerts
                            edited.remove(at: index)
                            customAlerts = edited
                        } label: { Label(value.label(model.state.settings.timeFormat), systemImage: "bell.badge").chip(active: true) }
                        .accessibilityLabel("Remove alert, \(value.label(model.state.settings.timeFormat))")
                    }
                    suggestions
                    Divider()
                    ScrollView(.horizontal,showsIndicators:false) {
                        HStack(spacing:18) {
                            if parent == nil {
                                Menu {
                                    DestinationPicker(selection:$list)
                                    Button("New list",systemImage:"plus") { focused = false; newList = true }
                                } label: { Label(model.state.folder(list)?.name ?? "Inbox",systemImage:"tray") }
                            }
                            Menu { PriorityPicker(value:$priority) } label: { Label(priority == "none" ? "Priority":priority.capitalized,systemImage:"flag") }
                            Button { editPlan(); focused = false; showingRepeat = true } label: { Label("Repeat",systemImage:"repeat") }
                            Button { expand() } label: { Label("Details",systemImage:"slider.horizontal.3") }
                        }.foregroundStyle(Color.ink).frame(minHeight:44)
                    }
                    // A typed deadline or work time shows in its own row, also before Details is open.
                    let dated = expanded || due != nil, worked = expanded || planBlock != nil
                    if dated || worked {
                        VStack(spacing:14) {
                            if dated { DeadlineControls(due:Binding(get:{ due },set:{ manual = $0; ignoreDate = true })) }
                            if dated && worked { Divider() }
                            if worked { WorkControls(block:Binding(get:{ planBlock },set:{ editPlan(); block = $0 }),due:due) }
                            if expanded {
                            Divider()
                            TextField("Prerequisites, one title per line",text:$prerequisites,axis:.vertical)
                            if !unmatched.isEmpty {
                                Text("No open task matches " + unmatched.map { "“\($0)”" }.joined(separator:", ") + ".")
                                    .font(.bodyText(13)).foregroundStyle(Color.muted).frame(maxWidth:.infinity,alignment:.leading)
                            }
                            Divider()
                            TextField("Tags, separated by commas",text:$tags)
                            Divider()
                            TextField("Steps, one per line",text:$steps,axis:.vertical).lineLimit(2...8)
                            Divider()
                            TextField("Notes",text:$notes,axis:.vertical).lineLimit(2...8)
                            Divider()
                            TextField("Links, one per line",text:$links,axis:.vertical).textInputAutocapitalization(.never).autocorrectionDisabled()
                            }
                        }.padding().surface()
                    } else if heightClass != .compact || !focused {
                        Text("Try “Book train tickets tomorrow 3pm”").font(.bodyText(13)).foregroundStyle(Color.muted)
                    }
                }
            }.scrollDismissesKeyboard(.interactively)
        }.padding(.horizontal,20).padding(.top,24)
        .presentationDetents([.height(320),.large],selection:$detent)
        .draft(!title.isEmpty || expanded || rule != nil,isPrivate:isPrivate)
        .onAppear { if mic { listen() } else { focused = true } }
        // End the keyboard transition before the sheet is suspended. Keep the draft in place.
        .onChange(of: phase) {
            if phase == .active {
                if resumeTitleFocus { focused = true }
                resumeTitleFocus = false
            } else if focused {
                resumeTitleFocus = true
                focused = false
            }
        }
        .task(id:ParseInput(text:title,list:list)) {
            guard ParseInput(text:title,list:list) != parsedInput else { return }
            try? await Task.sleep(for:.milliseconds(90))
            if !Task.isCancelled { reparse() }
        }
        .onDisappear { model.speech.stop() }
        .sheet(isPresented:$showingRepeat) {
            RepeatEditor(title:actualTitle,initial:rule,anchor:planBlock?.start.localDate ?? due?.localDate ?? model.now,isPrivate:isPrivate) { value in rule = value; return true }
        }
        .sheet(isPresented:$newList) { FolderEditor(id:nil) { list = $0 } }
    }
    @ViewBuilder var suggestions: some View {
        if matched { Button("Revert suggestion") { revertSuggestion() } }
        if !matched && !parsed.suggestions.isEmpty {
            Text("Suggestions").sectionLabel()
            ForEach(parsed.suggestions) { preset in
                HStack {
                    Button { apply(preset) } label: {
                        HStack {
                            if let link = preset.trackerLink, let t = model.state.tracking.item(link.trackerId), !t.isPrivate { Image(systemName:t.icon).accessibilityLabel(t.name) }
                            if preset.id == parsed.suggestions.first?.id { Image(systemName:"clock.arrow.circlepath") }
                            VStack(alignment:.leading,spacing:3) {
                                Text(preset.name).font(.bodyText(16,bold:true))
                                let line = preset.summary(model.state)
                                if !line.isEmpty { LengthText(line).font(.bodyText(13)).foregroundStyle(Color.muted) }
                            }
                        }.frame(maxWidth:.infinity,minHeight:50,alignment:.leading).contentShape(Rectangle())
                    }
                    Button { if model.send("dismissSuggestion",["id":preset.id]) { parsed.suggestions.removeAll { $0.id == preset.id } } } label: {
                        Image(systemName:"xmark").iconFont(13).frame(width:44,height:44)
                    }.accessibilityLabel("Dismiss \(preset.name)")
                }.padding(.leading,14).padding(.vertical,3)
                    .background(preset.id == parsed.suggestions.first?.id ? Color.wash : Color.sheet,in:RoundedRectangle(cornerRadius:12))
                    .overlay(RoundedRectangle(cornerRadius:12).stroke(preset.id == parsed.suggestions.first?.id ? Color.blueInk : Color.line))
            }
            Text("Tap to fill every field. You can still edit before adding.").font(.bodyText(13)).foregroundStyle(Color.muted)
        }
    }
    /// Brings `parsed` up to date with the current title and list.
    func reparse() {
        let input = ParseInput(text:title,list:list)
        guard input != parsedInput else { return }
        parsed = model.parse(title,list:list)
        parsedInput = input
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
        reparse()
        previousTitle = title; previousList = list
        matched = true
        suggestionId = preset.id
        customAlerts = parsed.alerts.isEmpty ? (preset.alerts.isEmpty ? nil : preset.alerts) : parsed.alerts
        manualPlan = true
        rule = parsed.repeatRule ?? preset.repeatRule
        block = planBlock ?? parsed.block ?? preset.block
        if block == nil, rule == nil, let minutes = preset.durationMin {
            block = model.suggestWork(before:due ?? preset.deadline,minutes:minutes)
        }
        prerequisites = preset.prerequisites.joined(separator:"\n")
        manual = due ?? preset.deadline
        ignoreDate = true
        title = preset.name
        priority = preset.priority
        if parent == nil, let saved = preset.listId { list = saved }
        steps = preset.steps.joined(separator:"\n")
        tags = preset.tags.joined(separator:", ")
        expand()
    }
    func revertSuggestion() {
        customAlerts = nil; matched = false; suggestionId = nil; manualPlan = false; block = nil; rule = nil
        title = previousTitle; list = previousList; manual = nil; ignoreDate = false
        priority = "none"; steps = ""; tags = ""; prerequisites = ""
    }
    func save() {
        // The sheet stays tappable during its dismissal transition.
        reparse()
        guard !submitting, !actualTitle.isEmpty else { return }
        submitting = true
        var fields: [String:Any] = ["title":actualTitle,"tags":tags.wordsByComma,"priority":priority,"steps":steps.nonemptyLines,"notes":notes.clean,"links":links.nonemptyLines]
        fields["deadline"] = due?.fields
        fields["listId"] = list
        fields["parentId"] = parent
        fields["suggestionId"] = suggestionId
        if !captureAlerts.isEmpty || customAlerts?.isEmpty == true { fields["alerts"] = captureAlerts.map { $0.payload } }
        fields["prerequisites"] = prerequisites.nonemptyLines
        fields["block"] = planBlock?.payload
        fields["repeatRule"] = planRule?.payload
        let skipped = unmatched.count
        if model.send("createTask",fields,toast:skipped == 0 ? "Task added" : "Task added · \(skipped) not linked") {
            dismiss()
        } else {
            submitting = false
        }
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
    var body: some View {
        EditorForm(title:id == nil ? "New list" : "Edit list",enabled:!name.clean.isEmpty,save:save,changed:changed,isPrivate:isPrivate || model.state.folder(id)?.isPrivate == true) {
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
            notes = item.notes; priority = item.priority; due = item.deadline
            firstWork = item.work(at:model.now); work = firstWork
        }
        .confirmationDialog("Change repeating task",isPresented:$scope,titleVisibility:.visible) {
            Button("This one") { if commit("one") { dismiss() } }
            Button("This and future") { if commit("future") { dismiss() } }
            Button("All") { if commit("all") { dismiss() } }
            Button("Cancel",role:.cancel) {}
        } message: { Text("Which occurrences should the new work time apply to?") }
    }
    private var changed: Bool {
        title != item.title || notes != item.notes || priority != item.priority || due != item.deadline || work != firstWork ||
            tags != item.tags.joined(separator:", ") || links != item.links.joined(separator:"\n")
    }
    func save() -> Bool {
        if work != firstWork && firstWork != nil && item.nextOccurrenceId != nil { scope = true; return false }
        return commit("all")
    }
    func commit(_ scope:String) -> Bool {
        var args:[String:Any] = ["id":item.id,"title":title.clean,"notes":notes,"priority":priority,"tags":tags.wordsByComma,"links":links.nonemptyLines]
        if due != item.deadline {
            args["clearDeadline"] = due == nil
            args["deadline"] = due?.fields
        }
        guard model.send("editTask",args) else { return false }
        guard work != firstWork else { return true }
        guard let old = firstWork else { return work.map { model.send("scheduleBlocks",["ids":[item.id],"block":$0.payload],toast:"Work scheduled") } ?? true }
        var change:[String:Any] = ["id":item.id,"scope":scope]
        change["occurrenceId"] = item.nextOccurrenceId
        if let work { change["block"] = work.payload } else { change["blockId"] = old.id }
        return model.send(work == nil ? "deleteBlock" : "editBlock",change,toast:work == nil ? "Block removed" : "Block updated")
    }
}
