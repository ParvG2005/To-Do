import SwiftUI

struct TrackStart: View {
    @Environment(Planner.self) var model
    @Environment(\.dismiss) var dismiss
    @State private var selection = "water"
    @State private var next = false
    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment:.leading,spacing:18) {
                    Text("Start from a template").font(.head(25))
                    Text("You can change every field later.").foregroundStyle(Color.muted)
                    Text("Templates").sectionLabel()
                    LazyVGrid(columns:[GridItem(.adaptive(minimum:94),spacing:10)],spacing:10) {
                        ForEach(model.state.tracking.starters,id:\.starterKind) { t in
                            let active = selection == (t.starterKind ?? "")
                            Button { selection = t.starterKind ?? "" } label: {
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
                    }
                    Text("Build your own").sectionLabel()
                    VStack(spacing:0) {
                        ForEach(TrackField.labels.indices,id:\.self) { index in
                            Button {
                                selection = ""
                                firstType = TrackField.types[index]
                                next = true
                            } label: {
                                HStack { Text(TrackField.labels[index]); Spacer(); Image(systemName:"plus") }.padding(14)
                            }
                            if index < TrackField.labels.count - 1 { Divider() }
                        }
                    }.surface()
                }.padding(20)
            }.background(Color.paper)
                .safeAreaInset(edge:.bottom) { Button { firstType = nil; next = true } label: { Text("Continue").fullButton() }.padding().background(Color.paper) }
                .navigationTitle("New tracker").navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement:.cancellationAction) { Button("Cancel") { dismiss() } } }
                .navigationDestination(isPresented:$next) {
                    if let t = model.state.tracking.starters.first(where:{ ($0.starterKind ?? "") == selection }) {
                        TrackEdit(original:prepared(t),nested:true)
                    }
                }
        }
    }
    @State private var firstType:String?
    func prepared(_ initial:Tracker) -> Tracker {
        var t = initial
        if t.starterKind == nil {
            t.name = ""
            if let firstType { t.fields = [TrackField(name:"",type:firstType)] }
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
    @State private var deleting = false
    @State private var healthFailure:String?
    @State private var repeatEditor = false
    let nested:Bool
    private static let extraIcons = ["moon","sun.max","clock","music.note","guitars","pianokeys","heart","leaf","bicycle","figure.walk",
                                     "book","pencil","paintbrush","camera","dumbbell","cup.and.saucer","fork.knife","drop","star"]
    init(original:Tracker,nested:Bool = false) { _t = State(initialValue:original); self.nested = nested }
    var body: some View {
        if nested { form } else { NavigationStack { form } }
    }
    private var form:some View {
        Form {
            Section("Name") {
                TextField(t.starterKind == "medication" ? "Medicine name" : "Tracker name",text:$t.name)
                if t.starterKind == "medication",let i = t.fields.firstIndex(where:{ $0.id == "dose" }) {
                    HStack {
                        TextField("Default dose",text:Binding(get:{ t.fields[i].defaultValue ?? "" },set:{ t.fields[i].defaultValue = $0 })).keyboardType(.decimalPad)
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
                        }.buttonStyle(.plain).accessibilityLabel(color).accessibilityAddTraits(t.color == color ? .isSelected : [])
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
                            ForEach(Array(Set(model.state.tracking.starters.map(\.icon) + Self.extraIcons + [t.icon])).sorted(),id:\.self) { icon in
                                Button { t.icon = icon } label: {
                                    Image(systemName:icon).frame(width:42,height:42).background(t.icon == icon ? Color.wash : Color.tray,in:RoundedRectangle(cornerRadius:9))
                                        .overlay(RoundedRectangle(cornerRadius:9).stroke(t.icon == icon ? Color.blueInk : .clear,lineWidth:1.5))
                                        .foregroundStyle(t.icon == icon ? Color.blueInk : Color.ink)
                                }.buttonStyle(.plain).id(icon)
                                    .accessibilityLabel(icon.split(separator:".").first.map(String.init) ?? icon)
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
                        TrackFieldEdit(field:$field,fields:t.fields,existing:!t.id.isEmpty && model.state.tracking.item(t.id)?.fields.contains { $0.id == field.id } == true)
                    } label: {
                        HStack { Image(systemName:"line.3.horizontal").foregroundStyle(Color.muted); Text(field.name.isEmpty ? "New field" : field.name)
                            Spacer(); Text(field.hidden ? "Hidden" : field.label).font(.bodyText(12)).chip() }
                    }
                }.onMove { t.fields.move(fromOffsets:$0,toOffset:$1) }
                Menu {
                    ForEach(TrackField.types.indices,id:\.self) { i in
                        Button(TrackField.labels[i]) {
                            let type = TrackField.types[i]
                            let unit = type == "duration" ? "min" : ""
                            t.fields.append(TrackField(name:TrackField.labels[i],type:type,unit:unit,displayUnit:unit,formula:type == "derived" ? "sum" : nil))
                        }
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
                    Text(healthFailure ?? "Reading imports up to 90 days of matching samples. Turning it off keeps existing entries.")
                        .font(.bodyText(14)).foregroundStyle(healthFailure == nil ? Color.muted : Color.signal)
                }
            }
            Section("Privacy") {
                Toggle("Private",isOn:$t.isPrivate).disabled(!model.lock.canUsePrivate)
                Text(model.lock.canUsePrivate ? "Hide values in widgets, search and notifications. Unlock with Face ID, Touch ID or your passcode." : "Set a device passcode to use Private.").font(.bodyText(14)).foregroundStyle(Color.muted)
            }
            if !t.id.isEmpty {
                Section {
                    Button("Archive tracker",systemImage:"archivebox") { t.archived = true; save() }
                    Button("Delete tracker",systemImage:"trash",role:.destructive) { deleting = true }
                }
            }
        }.scrollContentBackground(.hidden).background(Color.paper)
            .navigationTitle(t.id.isEmpty ? "New tracker" : "Edit tracker").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if !nested { ToolbarItem(placement:.cancellationAction) { Button("Cancel") { dismiss() } } }
                ToolbarItem(placement:.confirmationAction) { Button("Done") { save() }.disabled(!valid) }
            }
            .sheet(isPresented:$repeatEditor) {
                RepeatEditor(title:"Reminder",initial:t.repeatRule,anchor:model.now) { rule in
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
    var valid:Bool {
        guard !t.name.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty, t.fields.contains(where:{ !$0.hidden && $0.type != "derived" }) else { return false }
        return t.starterKind != "medication" || Double(t.fields.first { $0.id == "dose" }?.defaultValue ?? "") != nil
    }
    func closeDetail() {
        model.modal = nil
        if case .tracker = model.path.last { model.path.removeLast() }
    }
    func save() {
        Task {
            if t.isPrivate, !model.state.unlocked, !(await model.unlock()) { return }
            let linked = (t.healthRead || t.healthWrite) && !t.archived
            if linked {
                do { try await model.health.authorize(t) } catch {
                    healthFailure = "Allow access in Apple Health, or turn these off to save without sharing."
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
        HStack { Text("Value"); TextField("Target",value:$goal.target,format:.number).keyboardType(.decimalPad).multilineTextAlignment(.trailing)
            if let f = fields.first(where:{ $0.id == goal.fieldId }) { Text(f.unit).foregroundStyle(Color.muted) }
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
    let existing:Bool
    var body:some View {
        Form {
            TextField("Field name",text:$field.name)
            if !existing { Picker("Type",selection:$field.type) { ForEach(TrackField.types.indices,id:\.self) { i in Text(TrackField.labels[i]).tag(TrackField.types[i]) } } }
            if field.type != "derived" { Toggle("Required",isOn:$field.required) }
            if !existing && field.type == "number" {
                TextField("Unit",text:$field.unit).onChange(of:field.unit) { _,unit in field.displayUnit = unit }
            }
            if field.units.count > 1 {
                Picker("Display unit",selection:$field.displayUnit) { ForEach(field.units,id:\.self) { Text($0) } }
            }
            if ["single","multi"].contains(field.type) {
                Section("Options") {
                    ForEach($field.options) { $option in TextField("Option",text:$option.name) }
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
        }.navigationTitle("Field").navigationBarTitleDisplayMode(.inline)
    }
}
