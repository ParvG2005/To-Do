import SwiftUI

struct TaskRepeatEditor: View {
    @Environment(Planner.self) var model
    let id:String
    var body: some View {
        if let task = model.state.item(id) {
            RepeatEditor(title:task.title,initial:task.repeatRule,anchor:task.blocks.first?.start.localDate ?? task.deadline?.localDate ?? model.now,occurrence:task.nextOccurrenceId,isPrivate:!model.state.isPublic([id])) { rule,scope in
                var args:[String:Any] = ["id":id,"scope":scope]
                args["repeatRule"] = rule?.payload
                args["occurrenceId"] = task.nextOccurrenceId
                return model.send("setRepeat",args,toast:"Repeat updated")
            }
        }
    }
}
struct RepeatEditor: View {
    @Environment(Planner.self) var model
    @Environment(\.dismiss) var dismiss
    let title:String
    let initial:RepeatRule?
    let occurrence:String?
    let isPrivate:Bool
    /// A step of a template repeats, but there is nothing to pause yet.
    var pausable = true
    let save:(RepeatRule?,String)->Bool
    @State private var rule:RepeatRule
    @State private var first:RepeatRule
    @State private var scope = false
    @State private var remove = false
    @State private var time = Calendar.current.date(bySettingHour:9,minute:0,second:0,of:Date()) ?? Date()
    init(title:String,initial:RepeatRule?,anchor:Date,occurrence:String? = nil,isPrivate:Bool = true,save:@escaping (RepeatRule?,String)->Bool) {
        self.title = title; self.initial = initial; self.occurrence = occurrence; self.isPrivate = isPrivate; self.save = save
        let start = initial ?? RepeatRule(startDate:Dates.day(anchor))
        _rule = State(initialValue:start); _first = State(initialValue:start)
    }
    init(title:String,initial:RepeatRule?,anchor:Date,isPrivate:Bool = true,pausable:Bool = true,save:@escaping (RepeatRule?)->Bool) {
        self.init(title:title,initial:initial,anchor:anchor,occurrence:nil,isPrivate:isPrivate) { value,_ in save(value) }
        self.pausable = pausable
    }
    /// Thirty days on from the start, or from today once the series is under way, so it never ends in the past.
    static func defaultEnd(start:Date,now:Date) -> String { Dates.day(max(start,now).daysLater(30)) }
    var start:Date { rule.startDate.planDate ?? model.now }
    var today:String { Dates.day(model.now) }
    var paused:Bool { rule.paused(on:today) }
    var preview:String {
        guard let encoded = try? JSONEncoder().encode(rule),
              let days = try? JSONDecoder().decode([String].self,from:Data(model.store.preview(rule:String(decoding:encoded,as:UTF8.self)).utf8)) else { return "" }
        return days.isEmpty ? "No upcoming dates" : "Next · " + days.compactMap { $0.planDate?.label("EEE d MMM") }.joined(separator:", ")
    }
    var body: some View {
        NavigationStack {
            Form {
                Section("Frequency") {
                    Picker("Frequency",selection:$rule.frequency) {
                        ForEach(RepeatRule.frequencies,id:\.self) { Text($0.capitalized).tag($0) }
                    }.pickerStyle(.segmented).onChange(of:rule.frequency) { rule = rule.every(rule.frequency,model.calendar) }
                    RepeatDays(rule:$rule)
                    Text(rule.description).foregroundStyle(Color.muted)
                }
                Section("Times of day") {
                    ForEach(rule.times,id:\.self) { t in
                        HStack { Text(t.reminderTime(model.state.settings.timeFormat)); Spacer(); Button("Remove") { rule.times.removeAll { $0 == t } } }
                    }
                    HStack {
                        DatePicker("Time",selection:$time,displayedComponents:.hourAndMinute).labelsHidden()
                        Spacer()
                        Button("Add time") { let value = time.label("HH:mm"); if !rule.times.contains(value) { rule.times.append(value); rule.times.sort() } }
                    }
                    Toggle("Fixed time zone",isOn:Binding(get:{rule.zone != nil},set:{rule.zone = $0 ? TimeZone.current.identifier : nil}))
                    if rule.zone != nil {
                        Picker("Time zone",selection:Binding(get:{rule.zone ?? TimeZone.current.identifier},set:{rule.zone = $0})) {
                            ForEach(TimeZone.knownTimeZoneIdentifiers,id:\.self) { Text($0).tag($0) }
                        }
                    }
                }
                Section("Ends") {
                    Picker("Ends",selection:Binding(get:{rule.until != nil ? 1 : rule.count != nil ? 2 : 0},set:{ n in
                        rule.until = n == 1 ? Self.defaultEnd(start:start,now:model.now) : nil
                        rule.count = n == 2 ? 10 : nil
                    })) { Text("Never").tag(0); Text("On date").tag(1); Text("After").tag(2) }.pickerStyle(.inline).labelsHidden()
                    if rule.until != nil {
                        DatePicker("Through",selection:Binding(get:{rule.until?.planDate ?? start},set:{rule.until = Dates.day($0)}),in:start...,displayedComponents:.date)
                    }
                    if rule.count != nil { Stepper("\(rule.count ?? 1) times",value:Binding(get:{rule.count ?? 1},set:{rule.count = $0}),in:1...9999) }
                }
                Section("Skip rules") {
                    Toggle("Skip weekends",isOn:$rule.skipWeekends)
                    LabeledContent("Invalid dates",value:"Skipped")
                }
                if pausable { Section("Pause") {
                    Toggle("Pause series",isOn:Binding(get:{paused},set:{ on in
                        if on { rule.pauses.append(.init(start:today)) }
                        else { rule.pauses = rule.pauses.compactMap { p in
                            guard p.start <= today && (p.end ?? "9999-12-31") >= today else { return p }
                            return p.start == today ? nil : .init(start:p.start,end:Dates.day(model.now.daysLater(-1)))
                        } }
                    }))
                    if paused, let i = rule.pauses.indices.last {
                        Toggle("Set resume date",isOn:Binding(get:{rule.pauses.last?.end != nil},set:{ if rule.pauses.indices.contains(i) { rule.pauses[i].end = $0 ? Dates.day(model.now.daysLater(6)) : nil } }))
                        if let end = rule.pauses.last?.end?.planDate {
                            DatePicker("Resume on",selection:Binding(get:{end.daysLater(1)},set:{if rule.pauses.indices.contains(i) {rule.pauses[i].end = Dates.day($0.daysLater(-1))}}),in:model.now.daysLater(1)...,displayedComponents:.date)
                        }
                    }
                } }
                if initial != nil { Button("Remove repeat",role:.destructive) { submit(true) } }
            }.scrollContentBackground(.hidden).background(Color.paper)
            .safeAreaInset(edge:.bottom) { Label(preview,systemImage:"repeat").font(.bodyText(14,bold:true)).frame(maxWidth:.infinity,alignment:.leading).padding().background(Color.wash,in:RoundedRectangle(cornerRadius:12)).padding(.horizontal,18) }
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement:.principal) { VStack { Text("Repeat").font(.head(19)); Text(title).font(.bodyText(12)).lineLimit(1) } }
                ToolbarItem(placement:.cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement:.confirmationAction) { Button("Done") { submit(false) } }
            }
        }.draft(rule != first,isPrivate:isPrivate)
        .confirmationDialog("Change repeating task",isPresented:$scope,titleVisibility:.visible) {
            Button("This and future") { commit("future") }
            Button("All") { commit("all") }
        }
    }
    func submit(_ deleting:Bool) { remove = deleting; if occurrence == nil { commit("all") } else { scope = true } }
    func commit(_ value:String) { if save(remove ? nil : rule,value) { dismiss() } }
}
extension RepeatRule {
    static let frequencies = ["daily","weekly","monthly","yearly"]
    /// The same rule at another frequency. A weekly one starts with the weekday it begins on.
    func every(_ frequency:String, _ calendar:Calendar) -> RepeatRule {
        var rule = self
        rule.frequency = frequency
        rule.monthDay = nil; rule.nth = nil
        rule.weekdays = frequency == "weekly" ? [calendar.component(.weekday,from:startDate.planDate ?? .now)] : []
        return rule
    }
}
/// How often a rule repeats, when it starts and on which days.
struct RepeatDays: View {
    @Environment(Planner.self) var model
    @Binding var rule:RepeatRule
    private var start:Date { rule.startDate.planDate ?? model.now }
    var body: some View {
        Stepper("Every · \(rule.interval)",value:$rule.interval,in:1...9999)
        DatePicker("Starts",selection:Binding(get:{start},set:{rule.startDate = Dates.day($0)}),displayedComponents:.date)
        if rule.frequency == "weekly" { WeekdayButtons(days:$rule.weekdays) }
        if rule.frequency == "monthly" { monthly }
    }
    @ViewBuilder private var monthly: some View {
        Toggle("By weekday",isOn:Binding(get:{rule.nth != nil},set:{ on in
            rule.nth = on ? 1 : nil; rule.monthDay = nil; rule.weekdays = on ? [model.calendar.component(.weekday,from:start)] : []
        }))
        if rule.nth != nil {
            Picker("Week",selection:Binding(get:{rule.nth ?? 1},set:{rule.nth = $0})) {
                ForEach([1,2,3,4,5,-1],id:\.self) { Text($0 == -1 ? "Last" : "\($0)").tag($0) }
            }
            Picker("Day",selection:Binding(get:{rule.weekdays.first ?? 1},set:{rule.weekdays = [$0]})) {
                ForEach(1...7,id:\.self) { Text(model.calendar.weekdaySymbols[$0-1]).tag($0) }
            }
        } else {
            let day = rule.monthDay ?? model.calendar.component(.day,from:start)
            Stepper("Day \(day)",value:Binding(get:{day},set:{rule.monthDay = $0}),in:1...31)
        }
    }
}
struct WeekdayButtons: View {
    @Environment(Planner.self) var model
    @Binding var days:[Int]
    var body: some View {
        HStack(spacing:2) {
            ForEach(0..<7,id:\.self) { n in
                let d = (model.calendar.firstWeekday-1+n)%7+1
                Button {
                    if days.contains(d) { days.removeAll { $0 == d } } else { days.append(d); days.sort() }
                } label: {
                    Text(model.calendar.veryShortWeekdaySymbols[d-1]).font(.bodyText(14,bold:true)).frame(maxWidth:.infinity,minHeight:40)
                        .foregroundStyle(days.contains(d) ? Color.white : Color.ink).background(days.contains(d) ? Color.action : Color.tray,in:Circle())
                }.buttonStyle(.borderless).accessibilityLabel(model.calendar.weekdaySymbols[d-1]).accessibilityAddTraits(days.contains(d) ? .isSelected : [])
            }
        }
    }
}
