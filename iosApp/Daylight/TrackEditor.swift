import SwiftUI

struct TrackStart: View {
    @Environment(Planner.self) var model
    @Environment(\.dismiss) var dismiss
    @State private var selection = "water"
    /// The one open group; nil until a header is tapped, then "" when all are closed.
    @State private var group:String?
    @State private var next = false
    @State private var firstType = TrackField.types[0]
    /// Three tiles in a row, fewer with large text, so no name breaks inside a word.
    @ScaledMetric(relativeTo:.subheadline) private var tileWidth:CGFloat = 94
    var body: some View {
        let data = model.state.tracking
        let open = group ?? data.starterGroups.first?.name
        NavigationStack {
            ScrollView {
                VStack(alignment:.leading,spacing:18) {
                    VStack(alignment:.leading,spacing:6) {
                        Text("Start from a template").font(.head(25))
                        Text("You can change every field later.").foregroundStyle(Color.muted)
                    }
                    VStack(spacing:0) {
                        ForEach(data.starterGroups) { group in
                            if group.id != data.starterGroups.first?.id { Divider() }
                            section(group,data.templates(group),open:open == group.name)
                        }
                    }.surface()
                    if data.starters.contains(where:{ $0.starterKind == nil }) { custom }
                    if let t = data.starters.first(where:{ $0.starterKind == selection }) { preview(prepared(t)) }
                }.padding(20)
            }.background(Color.paper)
                .safeAreaInset(edge:.bottom) { Button { next = true } label: { Text("Continue").fullButton() }.padding().background(Color.paper) }
                .navigationTitle("New tracker").navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement:.cancellationAction) { Button("Cancel") { dismiss() } } }
                .navigationDestination(isPresented:$next) {
                    if let t = model.state.tracking.starters.first(where:{ ($0.starterKind ?? "") == selection }) {
                        TrackEdit(original:prepared(t),nested:true)
                    }
                }
                .onChange(of:next) { if !next { model.drafts = [:] } }
        }.interactiveDismissDisabled(!model.drafts.isEmpty)
    }
    private func section(_ group:StarterGroup, _ templates:[Tracker], open:Bool) -> some View {
        VStack(spacing:0) {
            Button { self.group = open ? "" : group.name } label: {
                HStack(spacing:12) {
                    Image(systemName:group.icon).foregroundStyle(Color.blueInk).frame(width:28).accessibilityHidden(true)
                    VStack(alignment:.leading,spacing:2) {
                        Text(group.name).font(.type(.titleMd)).foregroundStyle(Color.ink)
                        if !open {
                            Text(templates.prefix(3).map(\.name).joined(separator:", ") + (templates.count > 3 ? "…" : ""))
                                .font(.bodyText(13)).foregroundStyle(Color.muted)
                        }
                    }.multilineTextAlignment(.leading)
                    Spacer(minLength:8)
                    Image(systemName:open ? "chevron.up" : "chevron.down").font(.type(.labelLg)).foregroundStyle(Color.muted).accessibilityHidden(true)
                }.padding(.horizontal,14).padding(.vertical,8).frame(minHeight:56).contentShape(Rectangle())
            }.buttonStyle(.plain).accessibilityValue(open ? "Expanded" : "Collapsed")
            if open {
                LazyVGrid(columns:[GridItem(.adaptive(minimum:tileWidth),spacing:10)],spacing:10) {
                    ForEach(templates,id:\.starterKind) { tile($0) }
                }.padding([.horizontal,.bottom],12)
            }
        }
    }
    private func tile(_ t:Tracker) -> some View {
        let active = selection == t.starterKind
        return Button { selection = t.starterKind ?? "" } label: {
            VStack(spacing:7) {
                Image(systemName:t.icon).font(.title3)
                Text(t.name).font(.bodyText(15,bold:true))
                Text(t.isPrivate ? "Private" : t.fields.first.map { $0.unit.isEmpty ? $0.name : $0.unit } ?? "Your fields")
                    .font(.bodyText(12)).lineLimit(1).foregroundStyle(Color.muted)
            }.frame(maxWidth:.infinity,minHeight:98)
                .background(active ? Color.wash : Color.sheet,in:RoundedRectangle(cornerRadius:12))
                .overlay(RoundedRectangle(cornerRadius:12).stroke(active ? Color.blueInk : Color.line))
                .foregroundStyle(active ? Color.blueInk : Color.ink)
        }.accessibilityAddTraits(active ? .isSelected : [])
    }
    /// A tracker without a template starts from one field.
    @ViewBuilder private var custom: some View {
        let active = selection.isEmpty
        VStack(spacing:0) {
            Button { selection = "" } label: {
                HStack(spacing:12) {
                    Image(systemName:"slider.horizontal.3").foregroundStyle(Color.blueInk).frame(width:28).accessibilityHidden(true)
                    Text("Build your own").font(.type(.titleMd)).foregroundStyle(active ? Color.blueInk : Color.ink)
                    Spacer(minLength:8)
                    if active { Image(systemName:"checkmark").foregroundStyle(Color.blueInk).accessibilityHidden(true) }
                }.padding(.horizontal,14).frame(minHeight:56).contentShape(Rectangle())
            }.buttonStyle(.plain).accessibilityAddTraits(active ? .isSelected : [])
            if active {
                Divider()
                HStack {
                    Text("First field")
                    Spacer(minLength:8)
                    Picker("First field",selection:$firstType) {
                        ForEach(TrackField.types.indices,id:\.self) { Text(TrackField.labels[$0]).tag(TrackField.types[$0]) }
                    }.labelsHidden()
                }.padding(.horizontal,14).frame(minHeight:52)
            }
        }.background(active ? Color.wash : Color.clear).clipShape(RoundedRectangle(cornerRadius:12)).surface()
    }
    private func preview(_ t:Tracker) -> some View {
        VStack(alignment:.leading,spacing:6) {
            // Named, because its group may be closed.
            Label(model.state.tracking.starters.first { $0.starterKind == t.starterKind }?.name ?? t.name,systemImage:t.icon)
                .font(.type(.titleMd)).foregroundStyle(Color.ink)
            Text(t.fields.filter { !$0.hidden }.map { $0.unit.isEmpty ? $0.name : "\($0.name) (\($0.unit))" }.joined(separator:", "))
            if let goal = t.goalSummary { Text("Goal: " + goal) }
        }.font(.bodyText(14)).foregroundStyle(Color.muted).frame(maxWidth:.infinity,alignment:.leading)
    }
    func prepared(_ initial:Tracker) -> Tracker {
        var t = initial
        if t.starterKind == nil {
            t.name = ""
            t.fields = [.fresh(firstType)]
        }
        if t.starterKind == "medication" {
            t.name = ""
            t.alerts = model.state.settings.alertDefaults.recurringMin.map { [TaskReminder(id:UUID().uuidString,anchor:"occurrence",offsetMin:$0)] } ?? []
        }
        if !model.lock.canUsePrivate { t.isPrivate = false }
        for i in t.fields.indices {
            let unit = t.fields[i].unit
            var adjusted = unit
            if t.starterKind == "spending", t.fields[i].id == "amount" { adjusted = Locale.current.currency?.identifier ?? "USD" }
            if Locale.current.measurementSystem == .us {
                if unit == "kg" { adjusted = "lb" }
                if unit == "cm" { adjusted = "in" }
            }
            t.fields[i].unit = adjusted
            t.fields[i].displayUnit = adjusted
        }
        return t
    }
}

struct TrackEdit: View {
    @Environment(Planner.self) var model
    @Environment(\.dismiss) var dismiss
    @State private var t:Tracker
    @State private var original:Tracker
    @State private var deleting = false
    @State private var repeatEditor = false
    let nested:Bool
    private static let extraIcons = ["moon","sun.max","clock","music.note","guitars","pianokeys","heart","leaf","bicycle","figure.walk",
                                     "book","pencil","paintbrush","camera","dumbbell","cup.and.saucer","fork.knife","drop","star"]
    static func icons(_ starters:[Tracker]) -> [String] { Array(Set(starters.map(\.icon) + extraIcons)).sorted() }
    static let iconNames = ["bed.double":"Bed","bicycle":"Bicycle","book":"Book","brain.head.profile":"Mind","camera":"Camera","clock":"Clock",
                            "creditcard":"Card","cup.and.saucer":"Cup","drop":"Drop","dumbbell":"Dumbbell","face.smiling":"Smile","figure.run":"Running",
                            "figure.walk":"Walking","fork.knife":"Food","guitars":"Guitar","heart":"Heart","leaf":"Leaf","moon":"Moon","music.note":"Music",
                            "paintbrush":"Paintbrush","paintpalette":"Palette","pencil":"Pencil","pianokeys":"Piano","pills":"Pills","scalemass":"Scales",
                            "square.grid.2x2":"Grid","star":"Star","sun.max":"Sun","waterbottle":"Water bottle"]
    static func name(icon:String) -> String { iconNames[icon] ?? icon.replacing(".",with:" ").capitalized }
    init(original:Tracker,nested:Bool = false) { _t = State(initialValue:original); _original = State(initialValue:original); self.nested = nested }
    var body: some View {
        Group { if nested { form } else { NavigationStack { form } } }
            .draft(t != original,isPrivate:t.isPrivate || original.isPrivate,pushed:nested)
    }
    /// The field as the store or the starter template has it; nil for one added here, which can still be removed.
    private func fixed(_ id:String) -> TrackField? {
        (model.state.tracking.item(t.id) ?? model.state.tracking.starters.first { $0.starterKind == t.starterKind })?.fields.first { $0.id == id }
    }
    private func remove(_ id:String) {
        t.fields.removeAll { $0.id == id }
        for i in t.fields.indices { t.fields[i].inputs.removeAll { $0 == id } }
        if t.goal?.fieldId == id { t.goal?.fieldId = nil }
    }
    private var form:some View {
        Form {
            Section("Name") {
                TextField(t.starterKind == "medication" ? "Medicine name" : "Tracker name",text:$t.name)
                if t.starterKind == "medication",let i = t.fields.firstIndex(where:{ $0.id == "dose" }) {
                    HStack {
                        TextField("Default dose",text:Binding(get:{ t.fields[i].defaultValue ?? "" },set:{ t.fields[i].defaultValue = $0 })).numberKeys(decimal: true)
                        TextField("Unit",text:$t.fields[i].unit).frame(width:64).disabled(!t.id.isEmpty)
                            .onChange(of:t.fields[i].unit) { _,v in t.fields[i].displayUnit = v }
                    }
                }
                if t.starterKind == "water" && t.id.isEmpty {
                    Picker("Amount",selection:$t.fields[0].unit) {
                        ForEach(["glasses","ml","oz"],id:\.self) { Text($0) }
                    }.pickerStyle(.segmented).onChange(of:t.fields[0].unit) { _,unit in
                        t.fields[0].displayUnit = unit
                        t.fields[0].type = unit == "glasses" ? "count" : "number"
                        t.goal?.target = unit == "glasses" ? 8 : unit == "oz" ? 64 : 2000
                    }
                }
            }
            Section("Colour") {
                HStack {
                    ForEach(Tracker.colors,id:\.self) { color in
                        Button { t.color = color } label: {
                            Circle().fill(Tracker.tint(color)).overlay { if t.color == color { Image(systemName:"checkmark").foregroundStyle(.white) } }
                                .frame(maxWidth:34).aspectRatio(1,contentMode:.fit)
                        }.buttonStyle(.plain).accessibilityLabel(color.capitalized).accessibilityAddTraits(t.color == color ? .isSelected : [])
                    }
                }
            }
            Section {
                HStack(spacing:12) {
                    Image(systemName:t.icon).font(.title3).foregroundStyle(t.tint)
                        .frame(width:44,height:44).background(t.tint.opacity(0.14),in:Circle())
                    Text("Tap an icon below to change it").font(.bodyText(14)).foregroundStyle(Color.muted)
                }.accessibilityElement(children:.combine)
                ScrollViewReader { proxy in
                    ScrollView(.horizontal) {
                        HStack {
                            ForEach(Set(Self.icons(model.state.tracking.starters) + [t.icon]).sorted(),id:\.self) { icon in
                                Button { t.icon = icon } label: {
                                    Image(systemName:icon).frame(width:42,height:42).background(t.icon == icon ? Color.wash : Color.tray,in:RoundedRectangle(cornerRadius:9))
                                        .overlay(RoundedRectangle(cornerRadius:9).stroke(t.icon == icon ? Color.blueInk : .clear,lineWidth:1.5))
                                        .foregroundStyle(t.icon == icon ? Color.blueInk : Color.ink)
                                }.buttonStyle(.plain).id(icon)
                                    .accessibilityLabel(Self.name(icon:icon))
                                    .accessibilityAddTraits(t.icon == icon ? .isSelected : [])
                            }
                        }
                    }.scrollIndicators(.hidden)
                        .onAppear { proxy.scrollTo(t.icon,anchor:.center) }
                }
            } header: { Text("Icon") }
            Section("Fields") {
                ForEach($t.fields) { $field in
                    NavigationLink {
                        TrackFieldEdit(field:$field,fields:t.fields,fixedOptions:Set(fixed(field.id)?.options.map(\.id) ?? []),changed:t != original,existing:!t.id.isEmpty && model.state.tracking.item(t.id)?.fields.contains { $0.id == field.id } == true)
                    } label: {
                        HStack { Image(systemName:"line.3.horizontal").foregroundStyle(Color.muted); Text(field.name.isEmpty ? "New field" : field.name)
                            Spacer(); Text(field.hidden ? "Hidden" : field.label).font(.bodyText(12)).chip()
                            if fixed(field.id) == nil {
                                Button { remove(field.id) } label: { Image(systemName:"minus.circle") }
                                    .buttonStyle(.borderless).accessibilityLabel("Remove \(field.name.isEmpty ? "field" : field.name)")
                            }
                        }
                    }
                }.onMove { t.fields.move(fromOffsets:$0,toOffset:$1) }
                Menu {
                    ForEach(TrackField.types.indices,id:\.self) { i in
                        Button(TrackField.labels[i]) { t.fields.append(.fresh(TrackField.types[i])) }
                    }
                } label: { Label("Add field",systemImage:"plus") }
            }
            Section("Goal") {
                Toggle("Cadence goal",isOn:Binding(get:{ t.goal != nil },set:{ t.goal = $0 ? TrackGoal() : nil }))
                if let g = Binding($t.goal) { TrackGoalEdit(goal:g,fields:t.fields) }
            }
            Section("Reminders") {
                Button { repeatEditor = true } label: {
                    Label(t.repeatRule.map { $0.description + " · " + $0.times.map { $0.reminderTime(model.state.settings.timeFormat) }.joined(separator:", ") } ?? "Add reminder",systemImage:"bell")
                }
                if t.repeatRule != nil {
                    ForEach(t.alerts) { alert in
                        HStack {
                            Text(alert.label(model.state.settings.timeFormat))
                            Spacer()
                            Button { t.alerts.removeAll { $0.id == alert.id } } label: { Image(systemName:"minus.circle") }
                                .buttonStyle(.borderless).accessibilityLabel("Remove alert")
                        }
                    }
                    Menu("Add alert") {
                        ForEach([0,5,10,15,30,60,120],id:\.self) { minutes in
                            Button(minutes == 0 ? "At time" : "\(minutes.reminderInterval) before") {
                                if !t.alerts.contains(where:{$0.offsetMin == -minutes && $0.time == nil}) {
                                    t.alerts.append(TaskReminder(id:UUID().uuidString,anchor:"occurrence",offsetMin:-minutes))
                                }
                            }
                        }
                    }
                }
                if t.repeatRule != nil && t.starterKind != "medication" { Button("Remove reminders",role:.destructive) { t.repeatRule = nil; t.alerts = [] } }
                Picker("Check-ins",selection:$t.checkIn) {
                    ForEach(["auto","pinned","hidden"],id:\.self) { Text($0.capitalized) }
                }
            }
            if ["fitness","sleep","water","period"].contains(t.starterKind ?? ""), TrackHealth.available {
                // Optional health platform access in the tracker form (06 New tracker), as on Android.
                Section("Apple Health") {
                    Toggle("Read from Apple Health",isOn:$t.healthRead)
                    Toggle("Write new manual entries",isOn:$t.healthWrite)
                    Text("Reading imports up to 90 days of matching samples. Turning it off keeps existing entries.")
                        .font(.bodyText(14)).foregroundStyle(Color.muted)
                }
            }
            Section("Privacy") {
                Toggle("Private",isOn:$t.isPrivate).disabled(!model.lock.canUsePrivate)
                Text(model.lock.canUsePrivate ? "Hide values in widgets, search and notifications. Unlock with Face ID, Touch ID or your passcode." : "Set a device passcode to use Private.").font(.bodyText(14)).foregroundStyle(Color.muted)
            }
            if !t.id.isEmpty {
                Section {
                    Button("Archive tracker",systemImage:"archivebox") { save(archiving:true) }
                    Button("Delete tracker",systemImage:"trash",role:.destructive) { deleting = true }
                }
            }
        }.scrollContentBackground(.hidden).background(Color.paper)
            .navigationTitle(t.id.isEmpty ? "New tracker" : "Edit tracker").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if !nested { ToolbarItem(placement:.cancellationAction) { Button("Cancel") { dismiss() } } }
                ToolbarItem(placement:.confirmationAction) { Button("Done") { save() } }
            }
            .sheet(isPresented:$repeatEditor) {
                RepeatEditor(title:"Reminder",initial:t.repeatRule,anchor:model.now,isPrivate:t.isPrivate || original.isPrivate) { rule in
                    t.repeatRule = rule
                    if rule != nil && t.repeatRule?.times.isEmpty == true { t.repeatRule?.times = ["09:00"] }
                    if rule == nil { t.alerts = [] }
                    else if t.alerts.isEmpty, let offset = model.state.settings.alertDefaults.recurringMin {
                        t.alerts = [TaskReminder(id:UUID().uuidString,anchor:"occurrence",offsetMin:offset)]
                    }
                    return true
                }
            }
            .confirmationDialog("Move this tracker and its entries to Recently Deleted?",isPresented:$deleting,titleVisibility:.visible) {
                Button("Delete tracker",role:.destructive) {
                    if model.send("deleteTracker",["id":t.id],toast:"Tracker deleted") { closeDetail() }
                }
            }
    }
    func closeDetail() {
        model.modal = nil
        if case .tracker = model.path.last { model.path.removeLast() }
    }
    func save(archiving:Bool = false) {
        var draft = t.cleaned(saved:model.state.tracking.item(t.id))
        if archiving { draft.archived = true }
        if let missing = draft.missing { model.error = missing; return }
        Task { [t = draft] in
            if t.isPrivate, !model.state.unlocked, !(await model.unlock()) { return }
            let relinked = t.healthRead != original.healthRead || t.healthWrite != original.healthWrite
            if relinked && (t.healthRead || t.healthWrite) && !t.archived {
                do { try await model.health.authorize(t,was:original) } catch {
                    model.error = TrackHealth.denied
                    return
                }
            }
            if model.send("saveTracker",["tracker":t.payload],toast:t.archived ? "Tracker archived" : "Tracker saved") {
                if t.archived { closeDetail() } else { model.modal = nil }
                if t.healthRead && !t.archived { await model.health.refresh(model) }
            }
        }
    }
}

private struct TrackGoalEdit:View {
    @Environment(Planner.self) var model
    @Binding var goal:TrackGoal
    let fields:[TrackField]
    var body:some View {
        Picker("Comparison",selection:$goal.atMost) { Text("At least").tag(false); Text("At most").tag(true) }.pickerStyle(.segmented)
        HStack { Text("Value"); TextField("Target",value:$goal.target,format:.number).numberKeys(decimal: true).multilineTextAlignment(.trailing)
            if let f = fields.first(where:{ $0.id == goal.fieldId }) { Text(f.unit).foregroundStyle(Color.muted).lineLimit(1).layoutPriority(1) }
        }
        Picker("Target",selection:$goal.fieldId) {
            Text("Entry count").tag(String?.none)
            ForEach(fields.filter { !$0.hidden && ["number","count","duration","derived"].contains($0.type) }) { f in Text(f.name + " total").tag(Optional(f.id)) }
        }
        Picker("Period",selection:$goal.period) { ForEach(["day","week","month","custom"],id:\.self) { Text($0.capitalized) } }.pickerStyle(.segmented)
            .onChange(of:goal.period) { _,v in
                if v == "custom" { goal.start = Dates.day(model.now); goal.end = Dates.day(model.now.daysLater(6)) }
                else { goal.start = nil; goal.end = nil; goal.rangeId = nil }
            }
        if goal.period == "custom" {
            Picker("Dates",selection:$goal.rangeId) {
                Text("Fixed range").tag(String?.none)
                ForEach(model.state.ranges) { r in Text(r.name).tag(Optional(r.id)) }
            }
            if goal.rangeId == nil {
                DatePicker("From",selection:Binding(get:{ goal.start?.planDate ?? model.now },set:{ goal.start = Dates.day($0) }),displayedComponents:.date)
                DatePicker("Through",selection:Binding(get:{ goal.end?.planDate ?? model.now },set:{ goal.end = Dates.day($0) }),displayedComponents:.date)
            }
        }
    }
}

private struct TrackFieldEdit:View {
    @Binding var field:TrackField
    let fields:[TrackField]
    /// Options already saved or from the template; the others can be removed.
    let fixedOptions:Set<String>
    let changed:Bool
    let existing:Bool
    var body:some View {
        Form {
            TextField("Field name",text:$field.name)
            if !existing { Picker("Type",selection:$field.type) { ForEach(TrackField.types.indices,id:\.self) { i in Text(TrackField.labels[i]).tag(TrackField.types[i]) } }
                .onChange(of:field.type) { old,type in
                    let fresh = TrackField.fresh(type)
                    if field.name == TrackField.fresh(old).name { field.name = fresh.name }
                    field.unit = fresh.unit; field.displayUnit = fresh.unit; field.formula = fresh.formula; field.inputs = []
                } }
            if field.type != "derived" { Toggle("Required",isOn:$field.required) }
            if !existing && field.type == "number" {
                TextField("Unit",text:$field.unit).onChange(of:field.unit) { _,unit in field.displayUnit = unit }
            }
            if field.units.count > 1 {
                Picker("Display unit",selection:$field.displayUnit) { ForEach(field.units,id:\.self) { Text($0) } }
            }
            if ["single","multi"].contains(field.type) {
                Section("Options") {
                    ForEach(field.options) { option in
                        HStack {
                            // Looked up by ID, so an option can be removed while it is focused.
                            TextField("Option",text:Binding(get:{ field.options.first { $0.id == option.id }?.name ?? "" },set:{ name in
                                if let i = field.options.firstIndex(where:{ $0.id == option.id }) { field.options[i].name = name }
                            }))
                            if !fixedOptions.contains(option.id) {
                                Button { field.options.removeAll { $0.id == option.id } } label: { Image(systemName:"minus.circle") }
                                    .buttonStyle(.borderless).accessibilityLabel("Remove \(option.name.isEmpty ? "option" : option.name)")
                            }
                        }
                    }
                    Button("Add option",systemImage:"plus") { field.options.append(TrackOption(name:"")) }
                }
            }
            if field.type == "derived" {
                Picker("Calculate",selection:Binding(get:{ field.formula ?? "sum" },set:{ field.formula = $0; field.inputs = [] })) {
                    Text("Sum").tag("sum"); Text("Elapsed time").tag("elapsed")
                }
                Section("Select inputs in order") {
                    ForEach(fields.filter { !$0.hidden && $0.type == (field.formula == "elapsed" ? "time" : "number") }) { input in
                        Button { if field.inputs.contains(input.id) { field.inputs.removeAll { $0 == input.id } } else { field.inputs.append(input.id) } } label: {
                            HStack { Text(input.name); Spacer(); if let i = field.inputs.firstIndex(of:input.id) { Text(String(i+1)).chip(active:true) } }
                        }
                    }
                }
            }
            Toggle("Hide from new entries",isOn:$field.hidden)
            Text("Past entries keep their values.").font(.bodyText(14)).foregroundStyle(Color.muted)
        }.navigationTitle("Field").navigationBarTitleDisplayMode(.inline).interactiveDismissDisabled(changed)
    }
}
