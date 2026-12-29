import SwiftUI

enum PlanPeriod: String, CaseIterable { case day = "Day", week = "Week", month = "Month", custom = "Custom" }

struct PlanScreen: View {
    @Environment(Planner.self) var model
    @State var period = PlanPeriod.day
    @State private var date:Date?
    @State private var rangeID:String?
    @State private var customRange:SavedPeriod?
    var range:SavedPeriod? {
        get { if let rangeID { return model.state.ranges.first { $0.id == rangeID } }; return customRange }
        nonmutating set { rangeID = newValue?.id.isEmpty == false ? newValue?.id : nil; customRange = rangeID == nil ? newValue : nil }
    }
    @State private var edit = false
    @State private var filter = "All"
    @State private var choosingDate = false
    /// The chosen day after midnight: nil, which is today, once it was the old today or is past.
    static func kept(_ date:Date?, was:Date, now:Date) -> Date? {
        date.flatMap { Dates.day($0) == Dates.day(was) || Dates.day($0) < Dates.day(now) ? nil : $0 }
    }
    var current: Date { date ?? model.now }
    var cal: Calendar { model.calendar }
    var bounds: (Date,Date) {
        switch period {
        case .day: return (current,current)
        case .week:
            let first = current.daysLater(-((cal.component(.weekday,from:current)-cal.firstWeekday+7)%7))
            return (first,first.daysLater(6))
        case .month:
            let first = current.daysLater(1-cal.component(.day,from:current))
            return (first, first.daysLater((cal.range(of:.day,in:.month,for:first)?.count ?? 30)-1))
        case .custom: return (range ?? .next(7)).dates(model.now)
        }
    }
    var body: some View {
        let (first,last) = bounds
        let selection = period == .custom ? range : nil
        let report = model.planned(first,last,list:selection?.listId,tag:selection?.tag)
        let counted = model.recorded(first,last,list:selection?.listId,tag:selection?.tag) != nil
        ScrollView {
            VStack(alignment:.leading,spacing:16) {
                HStack(spacing:4) {
                    Picker("Plan period",selection:$period) {
                        ForEach(PlanPeriod.allCases,id:\.self) { Text($0.rawValue).tag($0) }
                    }.pickerStyle(.segmented).frame(minHeight:42)
                    Avatar()
                }
                if period == .custom { customHeader(report,first,last) }
                else { heading(report,first,last) }
                switch period {
                case .day:
                    if let day = report.days.first { DayContent(day:day) }
                case .week, .custom:
                    if period == .custom { RangeStrip(start:first,end:last) { date = $0; period = .day } }
                    LoadChart(report:report,selected:current,lists:period == .custom) { date = $0; period = .day }
                case .month:
                    MonthGrid(report:report,filter:$filter,selected:current) { date = $0; period = .day }
                }
                if period != .month { UnscheduledTray(ids:report.unscheduled) }
                if period == .custom || period == .month {
                    HStack {
                        metric(period == .month ? "\(report.commitments)" : report.minutes.durationLabel,period == .month ? "Commitments" : "Planned")
                        metric("\(report.deadlines)","Deadlines")
                        metric(period == .month ? counted ? "\(report.completed)" : "–" : report.recurringMinutes.durationLabel,period == .month ? "Done" : "Recurring",period == .month ? .moss : .plum)
                    }
                }
            }.padding(.horizontal,20).padding(.vertical,12)
        }.animation(.easeInOut(duration:0.18),value:period)
        .sheet(isPresented:$edit) { RangeEditor(period:range ?? .next(7)) { range = $0 } }
        .sheet(isPresented:$choosingDate) {
            ScrollView { VStack {
                DatePicker("Choose day",selection:Binding(get:{current},set:{date = $0; choosingDate = false}),displayedComponents:.date)
                    .datePickerStyle(.graphical).environment(\.calendar,cal)
                Button("Today") { date = model.now; choosingDate = false }.fullButton()
            }.padding() }.scrollBounceBehavior(.basedOnSize).sheetRoom(530).presentationBackground(Color.paper)
        }
        .onAppear(perform:takeFocus)
        // Month counts what was finished, and a day that is over keeps what it held. Other days need no history.
        .task(id:"\(period) \(Dates.day(first)) \(Dates.day(last)) \(selection?.listId ?? "") \(selection?.tag ?? "") \(model.changes)") {
            if period == .month || Dates.day(first) < Dates.day(model.now) { await model.readHistory(first,last,list:selection?.listId,tag:selection?.tag) }
        }
        .onChange(of:period == .day ? current : nil as Date?,initial:true) { model.planDay = $1 }
        .onChange(of:model.planFocus) { takeFocus() }
        .onChange(of:Dates.day(model.now)) { was,_ in date = Self.kept(date,was:was.planDate ?? model.now,now:model.now) }
        .onChange(of:model.state.ranges.map(\.id)) {
            if let id = range?.id, !id.isEmpty, !model.state.ranges.contains(where:{$0.id == id}) { range = nil }
        }
    }
    /// Shows the period and day an assistant reply asked for, once.
    private func takeFocus() {
        guard let focus = model.planFocus else { return }
        model.planFocus = nil
        if let p = focus.period { period = p }
        if let d = focus.date { date = cal.isDate(d,inSameDayAs:model.now) ? nil : d }
    }
    /// Opens My progress with these dates and filters. Plan keeps its own for the way back.
    private var progressLink: some View {
        Button("My progress") { model.path.append(.progress(model.progressRequest(period,current,range ?? .next(7)))) }
    }
    func metric(_ number:String,_ title:String,_ tint:Color = .ink) -> some View {
        VStack(alignment:.leading,spacing:6) {
            LengthText(number).font(.head(23)).foregroundStyle(tint)
            Text(title).sectionText().lineLimit(1).minimumScaleFactor(0.65)
        }.frame(maxWidth:.infinity,alignment:.leading).padding(10).surface()
    }
    func heading(_ r:PlanReport, _ first:Date, _ last:Date) -> some View {
        HStack(spacing:4) {
            if period == .day { arrow(-1) }
            Button { choosingDate = true } label: {
                VStack(alignment:period == .day ? .center : .leading,spacing:3) {
                    Text(period == .day ? first.label("EEE d MMM") : period == .month ? first.label("MMMM") : "Week \(cal.component(.weekOfYear,from:first))")
                        .font(.head(29)).tracking(-0.7)
                    LengthText(subtitle(r,first,last)).font(.bodyText(14)).foregroundStyle(Color.muted).multilineTextAlignment(period == .day ? .center : .leading)
                }.frame(maxWidth:.infinity,alignment:period == .day ? .center : .leading)
            }
            if period != .day { arrow(-1) }
            arrow(1)
            Menu {
                Button("Today") { date = model.now; period = .day }
                progressLink
                HistoryButtons()
            } label: { Image(systemName:"ellipsis").frame(width:36,height:44) }.accessibilityLabel("More")
        }.foregroundStyle(Color.ink)
    }
    func subtitle(_ r:PlanReport, _ first:Date, _ last:Date) -> String {
        if period == .month { return first.label("yyyy") }
        if period == .day { return "\(r.minutes.durationLabel) planned · \(r.due ?? r.deadlines) due" + (r.days.allSatisfy(\.hasCapacity) ? "" : " · Capacity not set") }
        return "\(first.label("d MMM")) – \(last.label("d MMM")) · \(r.minutes.durationLabel) planned"
    }
    func arrow(_ n:Int) -> some View {
        Button {
            if period == .month { date = cal.date(byAdding:.month,value:n,to:current) }
            else { date = current.daysLater(n * (period == .day ? 1 : 7)) }
        } label: { Image(systemName:n < 0 ? "chevron.left":"chevron.right").frame(width:40,height:44) }
        .accessibilityLabel(n < 0 ? "Previous" : "Next")
    }
    @ViewBuilder func customHeader(_ report:PlanReport,_ first:Date,_ last:Date) -> some View {
        HStack {
            Text(range?.name ?? "Next 7 days").font(.head(28))
            Spacer()
            Button("Edit") { edit = true }.frame(minHeight:44)
            Menu {
                Button("New range") { range = .next(7); edit = true }
                ForEach(model.state.ranges) { saved in Button(saved.name) { range = saved } }
                if let id = range?.id, !id.isEmpty {
                    Button("Delete range",role:.destructive) { if model.send("deleteRange",["id":id],toast:"Range deleted") { range = nil } }
                }
                progressLink
                HistoryButtons()
            } label: { Image(systemName:"ellipsis").frame(width:40,height:44) }.accessibilityLabel("Saved ranges")
        }
        LengthText("\(first.label("EEE d MMM")) – \(last.label("EEE d MMM")) · \(report.minutes.durationLabel) planned").font(.bodyText(14)).foregroundStyle(Color.muted)
        ScrollView(.horizontal,showsIndicators:false) {
            HStack {
                ForEach(model.state.ranges) { saved in Button(saved.name) { range = saved }.chip(active:range?.id == saved.id) }
                ForEach([7,14,30],id:\.self) { n in Button("Next \(n) days") { range = .next(n) }.chip(active:range?.rollingDays == n) }
                Button("This quarter") {
                    let month = cal.component(.month,from:model.now)
                    let start = cal.date(from:DateComponents(year:cal.component(.year,from:model.now),month:((month-1)/3)*3+1,day:1)) ?? model.now
                    select("This quarter",(cal.date(byAdding:.month,value:3,to:start) ?? start).daysLater(-1))
                }.chip()
                Menu("Until a deadline") {
                    let upcoming = model.state.visible.filter { !$0.done && ($0.deadline?.localDate ?? .distantPast) >= model.now }
                    if upcoming.isEmpty { Text("No upcoming deadlines") }
                    ForEach(upcoming) { task in Button(task.title) { select(task.title,task.deadline?.localDate ?? model.now) } }
                }.chip()
            }.frame(minHeight:44)
        }
    }
    func select(_ name:String,_ end:Date) {
        let last = min(max(end, model.now.daysLater(1)),model.now.daysLater(91))
        range = SavedPeriod(id:"",name:name,start:Dates.day(model.now),end:Dates.day(last))
    }
}
extension SavedPeriod {
    static func next(_ n:Int) -> Self { Self(id:"",name:"Next \(n) days",rollingDays:n) }
}

struct RangeEditor: View {
    @Environment(Planner.self) var model
    var period:SavedPeriod
    var onSave:(SavedPeriod)->Void
    @State private var name = ""
    @State private var tag = ""
    @State private var list:String?
    @State private var start = Date()
    @State private var end = Date()
    @State private var rolling = false
    @State private var length = 7
    @FocusState private var naming: Bool
    private var changed:Bool {
        let dates = period.dates(model.now)
        return name != period.name || tag != (period.tag ?? "") || list != period.listId || rolling != (period.rollingDays != nil) ||
            (rolling ? length != (period.rollingDays ?? 7) : [start,end].map(Dates.day) != [dates.0,dates.1].map(Dates.day))
    }
    var body: some View {
        EditorForm(title:period.id.isEmpty ? "Save range" : "Edit range",enabled:!name.clean.isEmpty,save:save,changed:changed,isPrivate:!model.state.isPublicList(list)) {
            Section("Name") { TextField("Name",text:$name).focused($naming).onAppear { naming = period.id.isEmpty } }
            Toggle("Start today and roll forward",isOn:$rolling)
            if rolling { Stepper("\(length) days",value:$length,in:2...92) }
            else {
                DatePicker("From",selection:$start,displayedComponents:.date)
                    .onChange(of:start) { end = min(max(end,start.daysLater(1)),start.daysLater(91)) }
                DatePicker("Through",selection:$end,in:start.daysLater(1)...start.daysLater(91),displayedComponents:.date)
            }
            Picker("List",selection:$list) {
                Text("All lists").tag(nil as String?)
                ForEach(model.state.folders.filter { !$0.isPrivate || model.state.unlocked }) { Text($0.name).tag(Optional($0.id)) }
            }
            TextField("Filter by tag",text:$tag)
        }.onAppear {
            name = period.name; list = period.listId; tag = period.tag ?? ""
            rolling = period.rollingDays != nil; length = period.rollingDays ?? 7
            (start,end) = period.dates(model.now)
        }
    }
    func save() -> Bool {
        var fields:[String:Any] = ["name":name.clean]
        if !period.id.isEmpty { fields["id"] = period.id }
        if rolling { fields["rollingDays"] = length } else { fields["start"] = Dates.day(start); fields["end"] = Dates.day(end) }
        fields["listId"] = list
        if !tag.clean.isEmpty { fields["tag"] = tag.clean }
        guard model.send("saveRange",fields,toast:"Range saved") else { return false }
        if let saved = model.state.ranges.last(where:{period.id.isEmpty ? $0.name == name.clean : $0.id == period.id}) { onSave(saved) }
        return true
    }
}

struct RangeStrip: View {
    @Environment(Planner.self) var model
    var start:Date, end:Date
    var choose:(Date)->Void
    var body: some View {
        let cal = model.calendar
        let from = cal.startOfDay(for:start)
        let through = cal.startOfDay(for:end)
        let first = from.daysLater(-((cal.component(.weekday,from:from) - cal.firstWeekday + 7)%7))
        let count = (cal.dateComponents([.day],from:first,to:through).day ?? 1) + 1
        let slots = ((count+6)/7)*7
        VStack(alignment:.leading,spacing:10) {
            HStack {
                Text(from.label("MMMM yyyy")).sectionLabel()
                Spacer()
                Text(from.label("d MMM") + " – " + through.label("d MMM")).font(.bodyText(13,bold:true)).foregroundStyle(Color.blueInk)
            }
            LazyVGrid(columns:Array(repeating:GridItem(.flexible(),spacing:0),count:7),spacing:4) {
                ForEach(0..<7,id:\.self) { i in
                    Text(cal.veryShortWeekdaySymbols[(i+cal.firstWeekday-1)%7]).font(.bodyText(12,bold:true)).foregroundStyle(Color.muted)
                }
                ForEach(7..<(7+slots),id:\.self) { i in
                    let d = first.daysLater(i-7)
                    let active = d >= from && d <= through
                    let endpoint = d == from || d == through
                    Button { choose(d) } label: {
                        Text(d.label("d")).font(.bodyText(14,bold:active))
                            .frame(width:34,height:34)
                            .foregroundStyle(endpoint ? Color.white : active ? Color.blueInk : Color.muted)
                            .background(endpoint ? Color.action : Color.clear,in:Circle())
                            .frame(maxWidth:.infinity)
                            .background { if active { Rectangle().fill(Color.wash).padding(.leading,d == from ? 16 : 0).padding(.trailing,d == through ? 16 : 0) } }
                    }.accessibilityLabel(d.label("EEEE d MMMM")).accessibilityAddTraits(active ? .isSelected : [])
                }
            }
        }.padding(14).surface()
    }
}
