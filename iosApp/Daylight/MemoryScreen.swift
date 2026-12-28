import SwiftUI

extension Suggestion {
    func summary(_ state:LibraryState) -> String {
        var parts = [String]()
        if let name = state.folder(listId)?.name ?? tags.first { parts.append(name) }
        if let durationMin { parts.append(durationMin.durationLabel) }
        if let timeOfDay {
            let f = Dates.format("HH:mm")
            if let time = f.date(from:timeOfDay) {
                parts.append(time.label(state.settings.timeFormat == "24" ? "HH:mm" : timeOfDay.hasSuffix(":00") ? "h a" : "h:mm a"))
            }
        }
        if let repeatRule { parts.append(repeatRule.description) }
        if let alert = alerts.first { parts.append(alert.label(state.settings.timeFormat)) }
        return parts.joined(separator:" · ")
    }
}
struct MemoryScreen: View {
    @Environment(Planner.self) var model
    @State private var confirm = false
    var body: some View {
        let items = model.state.memory
        ScrollView {
            VStack(alignment:.leading,spacing:20) {
                PageHeader(back:"Settings",title:"Memory")
                Text("Daylight remembers how you set up repeat tasks, on this iPhone only. Nothing leaves the device.").font(.bodyText(15)).foregroundStyle(Color.muted)
                Toggle("Pause learning",isOn:Binding(get:{model.state.settings.pauseLearning},set:{model.send("settings",["pauseLearning":$0])})).tint(.action).padding().surface()
                group("Pinned",items.filter(\.pinned))
                group("Learned",items.filter { !$0.pinned && $0.source == "pattern" })
                group("Saved presets",items.filter { !$0.pinned && $0.source == "user" })
                let builtins = items.filter { !$0.pinned && $0.source == "built-in" }
                if !builtins.isEmpty {
                    Text("Starter presets").sectionLabel()
                    LazyVGrid(columns:[GridItem(.adaptive(minimum:120),alignment:.leading)],alignment:.leading,spacing:10) {
                        ForEach(builtins) { item in
                            Button { model.modal = .memory(item) } label: {
                                Label(item.name,systemImage:item.muted ? "bell.slash":"bookmark").chip()
                            }
                        }
                    }.padding(14).surface()
                }
                Button("Forget all",role:.destructive) { confirm = true }.foregroundStyle(Color.signal).frame(minHeight:44)
                Text("Clears learned patterns, feedback and saved presets. Starter presets return to their defaults.").font(.bodyText(14)).foregroundStyle(Color.muted)
                Label("Private tasks are never learned.",systemImage:"lock").font(.bodyText(14)).foregroundStyle(Color.muted)
            }.padding(.horizontal,20).padding(.bottom,30)
        }.confirmationDialog("Forget learned patterns and feedback, and delete saved presets? This cannot be undone.",isPresented:$confirm,titleVisibility:.visible) {
            Button("Forget all",role:.destructive) { model.send("forgetAll",["confirmed":true]) }
        }
    }
    @ViewBuilder func group(_ name:String,_ setups:[Suggestion]) -> some View {
        if !setups.isEmpty {
            Text("\(name) · \(setups.count)").sectionLabel()
            LazyVStack(spacing:0) {
                ForEach(setups) { item in
                    HStack {
                        Button { model.modal = .memory(item) } label: {
                            VStack(alignment:.leading,spacing:3) {
                                Text(item.name).font(.bodyText(16,bold:true)).foregroundStyle(Color.ink)
                                LengthText(item.muted ? "Muted · dismissed \(item.dismissed)×" : item.summary(model.state)).font(.bodyText(13)).foregroundStyle(Color.muted)
                            }.frame(maxWidth:.infinity,minHeight:56,alignment:.leading).contentShape(Rectangle())
                        }
                        if item.muted { Button("Unmute") { model.send("editMemory",["id":item.id,"muted":false]) } }
                        else {
                            Button { model.send("editMemory",["id":item.id,"pinned":!item.pinned]) } label: {
                                Image(systemName:item.pinned ? "pin.fill" : "pin").frame(width:44,height:44)
                            }.accessibilityLabel(item.pinned ? "Unpin \(item.name)" : "Pin \(item.name)")
                        }
                    }.padding(.horizontal,14).padding(.vertical,4)
                    if item.id != setups.last?.id { Divider() }
                }
            }.surface()
        }
    }
}
struct MemoryEditor: View {
    @Environment(Planner.self) var model
    @Environment(\.dismiss) var dismiss
    var setup:Suggestion
    @State private var name = ""
    @State private var tags = ""
    @State private var steps = ""
    @State private var priority = "none"
    @State private var list:String?
    @State private var pinned = false
    @State private var muted = false
    @State private var confirm = false
    @State private var editingRepeat = false
    @State private var alerts = [TaskReminder]()
    @State private var time:Date?
    @State private var duration:Int?
    @State private var rule:RepeatRule?
    @State private var days = [Int]()
    private var savedTime:Date? { setup.timeOfDay.flatMap { Dates.format("HH:mm").date(from:$0) } }
    private var changed:Bool {
        name != setup.name || tags != setup.tags.joined(separator:", ") || steps != setup.steps.joined(separator:"\n") ||
            priority != setup.priority || list != setup.listId || pinned != setup.pinned || muted != setup.muted || time != savedTime ||
            duration != setup.durationMin || rule != setup.repeatRule || days != setup.weekdays || alerts != setup.alerts
    }
    var body: some View {
        EditorForm(title:"Edit suggestion",enabled:!name.clean.isEmpty,save:save,changed:changed,isPrivate:false) {
            TextField("Title",text:$name)
            Toggle("Pinned",isOn:$pinned).onChange(of:pinned) { if pinned { muted = false } }
            Toggle("Muted",isOn:$muted).disabled(pinned)
            Section("Setup") {
                Picker("List",selection:$list) {
                    Text("Inbox").tag(nil as String?)
                    ForEach(model.state.folders.filter { !$0.isPrivate }) { Text($0.name).tag(Optional($0.id)) }
                }
                PriorityPicker(value:$priority)
                TextField("Tags, separated by commas",text:$tags)
                TextField("Steps, one per line",text:$steps,axis:.vertical)
            }
            Section("Schedule") {
                Toggle("Time",isOn:Binding(get:{time != nil},set:{time = $0 ? model.now : nil}))
                if time != nil { DatePicker("At",selection:Binding(get:{time ?? model.now},set:{time = $0}),displayedComponents:.hourAndMinute) }
                Toggle("Duration",isOn:Binding(get:{duration != nil},set:{duration = $0 ? 30 : nil}))
                if let duration { Stepper(duration.durationLabel,value:Binding(get:{duration},set:{self.duration = $0}),in:1...1440,step:5) }
                WeekdayButtons(days:$days)
                Button(rule?.description ?? "Add repeat") { editingRepeat = true }
            }
            Section("Alerts") {
                ForEach(Array(alerts.enumerated()), id: \.offset) { index, alert in
                    Button(role: .destructive) { alerts.remove(at: index) } label: { Label(alert.label(model.state.settings.timeFormat), systemImage: "minus.circle") }
                }
                Menu("Add alert") {
                    ForEach([0, 5, 10, 15, 30, 60], id: \.self) { n in
                        Button(n == 0 ? "At time" : "\(n.reminderInterval) before") {
                            let alert = TaskReminder(anchor: "deadline", offsetMin: -n)
                            if !alerts.contains(alert) { alerts.append(alert) }
                        }
                    }
                    Button("Day before at 9 AM") {
                        let alert = TaskReminder(anchor: "deadline", daysBefore: 1, time: "09:00")
                        if !alerts.contains(alert) { alerts.append(alert) }
                    }
                }
            }
            Button("Forget",role:.destructive) { confirm = true }
        }.onAppear {
            name = setup.name; tags = setup.tags.joined(separator:", "); steps = setup.steps.joined(separator:"\n")
            list = setup.listId; priority = setup.priority; days = setup.weekdays; pinned = setup.pinned; muted = setup.muted
            time = savedTime
            duration = setup.durationMin; rule = setup.repeatRule; alerts = setup.alerts
        }.sheet(isPresented:$editingRepeat) {
            RepeatEditor(title:name,initial:rule,anchor:model.now,isPrivate:false) { value in rule = value; return true }
        }.confirmationDialog("Forget this suggestion? This cannot be undone.",isPresented:$confirm,titleVisibility:.visible) {
            Button("Forget",role:.destructive) { if model.send("forgetMemory",["id":setup.id,"confirmed":true]) { dismiss() } }
        }
    }
    func save() -> Bool {
        var fields:[String:Any] = ["id":setup.id,"pinned":pinned,"muted":muted,"name":name.clean,"tags":tags.wordsByComma,"steps":steps.nonemptyLines,"priority":priority,"weekdays":days]
        fields["timeOfDay"] = time?.label("HH:mm")
        fields["durationMin"] = duration
        fields["alerts"] = alerts.map { $0.payload }
        fields["repeatRule"] = rule?.payload
        fields["listId"] = list
        fields["clear"] = ["timeOfDay","durationMin","repeatRule","listId"].filter { fields[$0] == nil }
        return model.send("editMemory",fields)
    }
}
/// When to suggest work, and how much of it fits in each day. Every change is saved at once, like the rest of Settings.
struct CapacityScreen: View {
    @Environment(Planner.self) var model
    @State private var open:Int?
    @State private var start = Date()
    @State private var end = Date()
    private var hours: DisplayOptions.WorkHours? { model.state.settings.workHours }
    var body: some View {
        ScrollView {
            VStack(alignment:.leading,spacing:18) {
                PageHeader(back:"Settings",title:"Daily capacity")
                section("Working hours") {
                    Toggle("Suggest times only in working hours",isOn:Binding(get:{ hours != nil },set:{ on in
                        model.save(on ? "Working hours saved" : "Working hours off") { $0.saveWorkHours(start:on ? "09:00" : nil,end:on ? "18:00" : nil) }
                    })).tint(.action).padding(.horizontal,14).padding(.vertical,8).frame(minHeight:48)
                    if hours != nil {
                        Divider()
                        picker("Start",$start)
                        Divider()
                        picker("End",$end)
                        if end.minuteOfDay <= start.minuteOfDay {
                            Divider()
                            Fact(icon:"exclamationmark.circle",text:"Choose an end time after the start time.",tint:.signal).padding(14).frame(maxWidth:.infinity,alignment:.leading)
                        }
                    }
                }
                section("Time for planned work") {
                    ForEach(0..<7,id:\.self) { n in
                        if n > 0 { Divider() }
                        day((n+model.calendar.firstWeekday-1)%7)
                    }
                }
                Text("A day with no capacity shows its planned time only.").font(.type(.bodySm)).foregroundStyle(Color.muted)
            }.padding(20)
        }.onChange(of:hours,initial:true) { read() }
        // The wheel turns through many times; only the one it stops at is saved.
        .task(id:[start,end]) {
            guard let hours, start.minuteOfDay < end.minuteOfDay, start.label("HH:mm") != hours.start || end.label("HH:mm") != hours.end else { return }
            do { try await Task.sleep(for:.milliseconds(700)) } catch { return }
            saveHours()
        }.onDisappear(perform:saveHours)
    }
    private func read() {
        guard let hours else { return }
        start = time(hours.start); end = time(hours.end)
    }
    private func time(_ clock:String) -> Date { Dates.format("yyyy-MM-dd HH:mm").date(from:Dates.day(model.now) + " " + clock) ?? model.now }
    private func saveHours() {
        let from = start.label("HH:mm"), to = end.label("HH:mm")
        guard let hours, from < to, from != hours.start || to != hours.end else { return }
        model.save("Working hours saved") { $0.saveWorkHours(start:from,end:to) }
    }
    private func picker(_ name:String, _ value:Binding<Date>) -> some View {
        DatePicker(name,selection:value,displayedComponents:.hourAndMinute).clockFormat(model.state.settings.timeFormat)
            .padding(.horizontal,14).padding(.vertical,6).frame(minHeight:48)
    }
    private func section<Rows: View>(_ title:String, @ViewBuilder _ rows:() -> Rows) -> some View {
        VStack(alignment:.leading,spacing:8) {
            Text(title).sectionLabel()
            VStack(spacing:0) { rows() }.surface()
        }
    }
    static func label(_ minutes:Int?) -> String { minutes.map { $0 == 0 ? "Day off" : $0.durationLabel } ?? "Not set" }
    @ViewBuilder private func day(_ i:Int) -> some View {
        let minutes = model.state.settings.capacities[i], name = model.calendar.weekdaySymbols[i], shown = open == i
        Button { open = shown ? nil : i } label: {
            HStack {
                Text(name).foregroundStyle(Color.ink)
                Spacer(minLength:8)
                LengthText(Self.label(minutes)).monospacedDigit().foregroundStyle(Color.muted)
                Image(systemName:shown ? "chevron.up" : "chevron.down").iconFont(12,weight:.semibold).foregroundStyle(Color.muted).accessibilityHidden(true)
            }.padding(.horizontal,14).frame(minHeight:48).contentShape(Rectangle())
        }.accessibilityElement(children:.combine).accessibilityValue(shown ? "Expanded" : "Collapsed")
        if shown {
            VStack(alignment:.leading,spacing:4) {
                StepRow(name:name,value:Self.label(minutes),more:(minutes ?? 0) < 1440 ? { set(i,min(1440,(minutes ?? 0)+15)) } : nil,
                        less:(minutes ?? 0) > 0 ? { set(i,max(0,(minutes ?? 0)-15)) } : nil) {
                    LengthText(Self.label(minutes)).font(.type(.titleMd)).monospacedDigit()
                }
                HStack(spacing:24) {
                    Button("Not set") { set(i,nil) }.foregroundStyle(minutes == nil ? Color.muted : .blueInk).frame(minHeight:44).disabled(minutes == nil)
                    Button("Day off") { set(i,0) }.foregroundStyle(minutes == 0 ? Color.muted : .blueInk).frame(minHeight:44).disabled(minutes == 0)
                }.font(.type(.labelLg))
            }.padding(.horizontal,14).padding(.bottom,6)
        }
    }
    private func set(_ i:Int, _ minutes:Int?) {
        var all = model.state.settings.capacities
        all[i] = minutes
        let list = "[" + all.map { $0.map(String.init) ?? "null" }.joined(separator:",") + "]"
        model.save(nil) { $0.saveCapacity(minutes:list) }
    }
}
