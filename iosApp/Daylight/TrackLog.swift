import SwiftUI

struct TrackLog: View {
    @Environment(Planner.self) var model
    @Environment(\.dismiss) var dismiss
    let context:LogContext
    @State private var t:Tracker
    @State private var when:Date
    @State private var values:[String:TrackValue]
    @State private var adding:String?
    @State private var option = ""
    @State private var changed = false
    @State private var firstWhen:Date
    @State private var firstValues:[String:TrackValue]
    @State private var confirm = false
    /// The question about an entry that repeats one of the last few minutes.
    @State private var again:String?
    /// Set while a new task is being made: takes what it should log, and nothing is saved yet.
    let pick:(([TrackValue]) -> Void)?
    init(context:LogContext,pick:(([TrackValue]) -> Void)? = nil) {
        self.context = context
        self.pick = pick
        let t = context.tracker
        _t = State(initialValue:t)
        let when = context.entry?.date ?? context.initialDate ?? Date()
        _when = State(initialValue:when)
        _firstWhen = State(initialValue:when)
        var initial = Dictionary(uniqueKeysWithValues:(context.entry?.values ?? context.prefills).map { ($0.fieldId,$0) })
        for field in t.fields where !field.hidden && field.type != "derived" {
            if let stored = initial[field.id],field.displayUnit != field.unit,let n = Double(stored.value) {
                initial[field.id]?.value = String(field.convert(n))
            }
            if initial[field.id] != nil { continue }
            var value = field.defaultValue
            if field.type == "time" {
                if field.role == "scheduledTime", let occurrence = context.occurrenceId { value = String(occurrence.suffix(5)) }
                else { value = field.id == "bed" ? "23:00" : field.id == "wake" ? "07:00" : Date().label("HH:mm") }
            }
            if let value { initial[field.id] = TrackValue(fieldId:field.id,value:value) }
        }
        _values = State(initialValue:initial)
        _firstValues = State(initialValue:initial)
    }
    var body:some View {
        NavigationStack {
            ScrollView {
                VStack(alignment:.leading,spacing:18) {
                    if !linking {
                        DatePicker("Time",selection:$when,in:...Date(),displayedComponents:[.date,.hourAndMinute]).padding().surface()
                    } else {
                        Text("Completing this task logs these values.").foregroundStyle(Color.muted)
                    }
                    ForEach(t.fields.filter { !$0.hidden }) { f in
                        VStack(alignment:.leading,spacing:10) {
                            HStack {
                                Text(f.name).font(.bodyText(16,bold:true))
                                if !f.required { Text("Optional").foregroundStyle(Color.muted).font(.bodyText(13)) }
                                Spacer()
                                if !f.required && values[f.id] != nil { Button("Clear") { values[f.id] = nil }.font(.bodyText(14)) }
                            }
                            field(f)
                        }.padding(15).surface()
                    }
                    if let i = t.fields.firstIndex(where:{ $0.id == "calories" && $0.hidden }) {
                        Button("Add calories",systemImage:"plus") { t.fields[i].hidden = false; changed = true }
                    }
                    if let entry = context.entry {
                        if !entry.history.isEmpty {
                            DisclosureGroup("Edit history") {
                                ForEach(Array(entry.history.reversed().enumerated()),id:\.offset) { _,version in
                                    VStack(alignment:.leading) {
                                        Text({ let d = Date(timeIntervalSince1970:Double(version.editedAt)/1000); return d.label("d MMM yyyy") + " " + Dates.clock(d,model.state.settings.timeFormat) }()).font(.bodyText(13)).foregroundStyle(Color.muted)
                                        Text(t.summary(version.values,model.state.settings.timeFormat))
                                    }.frame(maxWidth:.infinity,alignment:.leading).padding(.vertical,8)
                                }
                            }
                        }
                        Button("Delete entry",systemImage:"trash",role:.destructive) { confirm = true }
                    }
                }.padding(20)
            }.background(Color.paper)
                .navigationTitle(!linking ? (context.entry == nil ? "Log " + t.name : "Edit entry") : "Link " + t.name)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement:.cancellationAction) { Button("Cancel") { dismiss() } }
                    ToolbarItem(placement:.confirmationAction) { Button("Save") { save() } }
                }
                .safeAreaInset(edge:.bottom) {
                    Button { save() } label: { Text(!linking ? "Save entry" : "Link tracker").fullButton() }.padding().background(Color.paper)
                }
                .confirmationDialog("Delete entry?",isPresented:$confirm,titleVisibility:.visible) {
                    if let entry = context.entry { Button("Delete entry",role:.destructive) {
                        if model.send("deleteEntry",["id":entry.id],toast:"Entry deleted") { dismiss() }
                    } }
                }
                .alert(t.name,isPresented:Binding(get:{ again != nil },set:{ if !$0 { again = nil } }),presenting:again) { _ in
                    Button("Log again") { save(agreed:true) }
                    Button("Cancel",role:.cancel) {}
                } message: { Text($0) }
                .alert("Add option",isPresented:Binding(get:{ adding != nil },set:{ if !$0 { adding = nil } })) {
                    TextField("Name",text:$option)
                    Button("Add") {
                        guard let i = t.fields.firstIndex(where:{ $0.id == adding }) else { return }
                        let item = TrackOption(name:option.trimmingCharacters(in:.whitespacesAndNewlines))
                        t.fields[i].options.append(item)
                        choose(t.fields[i],item.id)
                        option = ""; changed = true
                    }.disabled(option.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty)
                    Button("Cancel",role:.cancel) { option = "" }
                }
        }.draft(changed || when != firstWhen || values != firstValues,isPrivate:t.isPrivate || context.taskId.map { !model.state.isPublic([$0]) } ?? false)
    }
    private var linking:Bool { context.taskId != nil || pick != nil }
    func text(_ f:TrackField) -> Binding<String> {
        Binding(get:{ values[f.id]?.value ?? "" },set:{ values[f.id] = $0.isEmpty ? nil : TrackValue(fieldId:f.id,value:$0) })
    }
    func choose(_ f:TrackField,_ id:String) {
        var ids = values[f.id]?.choices ?? []
        if f.type == "single" { ids = [id] }
        else if ids.contains(id) { ids.removeAll { $0 == id } }
        else { ids.append(id) }
        values[f.id] = ids.isEmpty ? nil : TrackValue(fieldId:f.id,choices:ids)
    }
    @ViewBuilder func field(_ f:TrackField) -> some View {
        switch f.type {
        case "number","count","duration":
            HStack {
                TextField("0",text:text(f)).numberKeys(decimal: true).font(.head(24)).accessibilityLabel(f.name)
                Text(f.displayUnit).foregroundStyle(Color.muted).lineLimit(1).layoutPriority(1)
                if f.type == "count" {
                    Stepper("Count",value:Binding(get:{ Int(Double(values[f.id]?.value ?? "") ?? 0) },set:{ text(f).wrappedValue = String($0) }),in:0...999999).labelsHidden()
                }
            }
        case "yesNo":
            HStack {
                ForEach(["true","false"],id:\.self) { answer in
                    let label = f.role == "medicationTaken" ? (answer == "true" ? "Taken" : "Skipped") : (answer == "true" ? "Yes" : "No")
                    Button { text(f).wrappedValue = answer } label: { Text(label).chip(active:values[f.id]?.value == answer) }
                }
            }
        case "scale":
            HStack {
                ForEach(1..<6) { n in
                    let selected = values[f.id]?.value == String(n)
                    Button { text(f).wrappedValue = String(n) } label: {
                        Text(String(n)).font(.bodyText(16,bold:true)).frame(maxWidth:.infinity,minHeight:44)
                            .foregroundStyle(selected ? Color.white : Color.ink).background(selected ? Color.action : Color.tray,in:Capsule())
                    }.accessibilityAddTraits(selected ? .isSelected : [])
                }
            }
        case "single","multi":
            LazyVGrid(columns:[GridItem(.adaptive(minimum:86),spacing:6)],alignment:.leading,spacing:8) {
                ForEach(f.options) { item in
                    let selected = values[f.id]?.choices.contains(item.id) == true
                    Button { choose(f,item.id) } label: { Text(item.name).chip(active:selected) }.accessibilityAddTraits(selected ? .isSelected : [])
                }
                Button("Add",systemImage:"plus") { adding = f.id }.frame(minHeight:44)
            }
        case "time":
            DatePicker(f.name,selection:Binding(get:{ Dates.format("HH:mm").date(from:values[f.id]?.value ?? "") ?? model.now },set:{ text(f).wrappedValue = $0.label("HH:mm") }),displayedComponents:.hourAndMinute)
                .labelsHidden().disabled(f.role == "scheduledTime" && context.occurrenceId != nil)
        case "derived":
            Text(calculated(f)).font(.head(22)).foregroundStyle(t.tint)
        default:
            TextField(f.name,text:text(f),axis:.vertical).lineLimit(2...6).padding(12).background(Color.tray,in:RoundedRectangle(cornerRadius:10))
        }
    }
    func calculated(_ f:TrackField) -> String {
        let raw = f.inputs.compactMap { values[$0]?.value }
        if raw.count != f.inputs.count { return "Calculated" }
        if f.formula == "elapsed" {
            let minutes = raw.compactMap { Dates.format("HH:mm").date(from:$0) }.map { model.calendar.component(.hour,from:$0)*60 + model.calendar.component(.minute,from:$0) }
            if minutes.count == 2 { return ((minutes[1]-minutes[0]+1440)%1440).durationLabel }
        }
        return raw.compactMap(Double.init).reduce(0,+).formatted()
    }
    func save(agreed:Bool = false) {
        let input = t.fields.compactMap { field -> TrackValue? in
            guard !field.hidden,field.type != "derived",var value = values[field.id] else { return nil }
            if ["count","number","duration"].contains(field.type),let n = Double(value.value.replacingOccurrences(of:",",with:".")) {
                let stored = field.convert(n,storing:true)
                // Glasses are kept to the millilitre, as in the shared TrackMath.stored.
                value.value = String(field.unit == "glasses" ? (stored*250).rounded()/250 : stored)
            }
            return value
        }
        let at = context.entry?.date == when ? context.entry?.at : Int64(when.timeIntervalSince1970*1000)
        if !agreed, !linking, context.entry == nil, let at, model.state.tracking.repeated(t,input,at:at,occurrence:context.occurrenceId) != nil {
            again = t.starterKind == "medication" ? "You logged a dose a few minutes ago. Log another?" : "You logged the same a few minutes ago. Log it again?"
            return
        }
        if changed && !model.send("saveTracker",["tracker":t.payload]) { return }
        if let pick { pick(input); dismiss(); return }
        var args:[String:Any] = ["trackerId":t.id,"values":input.map(\.payload)]
        if let taskId = context.taskId {
            args["taskId"] = taskId
            if model.send("linkTracker",args,toast:"Tracker linked") { dismiss() }
        } else {
            args["at"] = at
            args["id"] = context.entry?.id
            args["occurrenceId"] = context.occurrenceId
            args["alertId"] = context.alertId
            if model.send("logEntry",args,toast:"Entry saved") {
                dismiss()
            }
        }
    }
}
