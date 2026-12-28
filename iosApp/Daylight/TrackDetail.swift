import SwiftUI
import Charts

struct TrackDetail:View {
    @Environment(Planner.self) var model
    @Environment(\.accessibilityReduceMotion) private var still
    @Environment(\.bottomBar) private var bar
    let id:String
    @State private var healthSheet = false
    /// Any moment of the month whose days are shown.
    @State private var month:Date?
    var body:some View {
        let book = model.state.tracking
        if let t = book.item(id),!t.locked,let p = book.stats(id) {
            let entries = book.logs(id), quick = model.quickLogs?.first { $0.trackerId == id }
            ScrollViewReader { scroll in ScrollView {
                VStack(alignment:.leading,spacing:18) {
                    HStack { NavBack(title:"Track"); Spacer()
                        if t.isPrivate { Label("Private",systemImage:"lock.open").font(.bodyText(13)).foregroundStyle(Color.muted) }
                        Button("Edit") { model.modal = .trackEdit(t) }
                    }
                    HStack {
                        Image(systemName:t.icon).foregroundStyle(t.tint).font(.title2).frame(width:46,height:46).background(t.tint.opacity(0.14),in:Circle())
                        Text(t.name).font(.head())
                    }
                    if let goal = t.goal {
                        Text((goal.atMost ? "At most " : "") + t.amount(goal.target) + (goal.period == "custom" ? " · Custom" : " / " + goal.period)).chip(active:true)
                        HStack(alignment:.top) {
                            if goal.period != "custom" {
                                metric("Current streak","\(p.streak) " + goal.period + (p.streak == 1 ? "" : "s"))
                            }
                            metric(goal.period == "custom" ? "Progress" : goal.period == "day" ? "Today" : "This " + goal.period,t.progressText(p.total))
                        }.fixedSize(horizontal:false,vertical:true)
                        if goal.period == "custom", let start = p.start, let end = p.end {
                            Text(start.dayLabel + " – " + end.dayLabel + (p.completed > 0 ? " · Met" : p.missed > 0 ? " · Missed" : "")).font(.bodyText(14))
                        } else {
                            let ended = p.completed+p.missed
                            Text("Best \(p.best)" + (ended > 0 ? " · \(p.completed) of \(ended) ended periods met (\(Int((Double(p.completed)/Double(ended)*100).rounded()))%)" : ""))
                                .font(.bodyText(14)).foregroundStyle(Color.muted)
                        }
                    }
                    if let quick, t.active, !quick.sheet { LogButtons(t:t,quick:quick) }
                    if t.starterKind == "period" { TrackCycle(t:t,p:p,entries:entries) }
                    else if t.starterKind == "medication" {
                        DoseRows(t:t)
                    }
                    TrackChart(t:t,entries:entries) { key in
                        if key.count > 7 { model.modal = .trackDay(id,key) }
                        else if let first = (key + "-01").planDate { month = first; withAnimation(still ? nil : .default) { scroll.scrollTo("month",anchor:.center) } }
                    }
                    MonthHistory(t:t,month:Binding(get:{ month ?? model.now },set:{ month = $0 })).id("month")
                    settings(t,quick)
                    HStack { Text("Recent").sectionLabel(); Spacer(); Text(String(entries.count)).sectionText() }
                    if entries.isEmpty { Text("No entries yet.").foregroundStyle(Color.muted).padding() }
                    else {
                        LazyVStack(spacing:0) {
                            ForEach(entries) { entry in
                                Button { model.modal = .trackLog(LogContext(tracker:t,entry:entry)) } label: {
                                    HStack(alignment:.top,spacing:12) {
                                        Image(systemName:t.icon).foregroundStyle(t.tint)
                                        VStack(alignment:.leading,spacing:5) {
                                            if t.starterKind == "sleep", let duration = entry.value("duration").flatMap(Int.init) {
                                                LengthText(duration.durationLabel).font(.bodyText(16,bold:true))
                                                let details = entry.values.filter { $0.fieldId != "duration" }
                                                Text(t.summary(details,model.state.settings.timeFormat)).font(.bodyText(14)).foregroundStyle(Color.muted).multilineTextAlignment(.leading)
                                            } else { Text(t.summary(entry.values,model.state.settings.timeFormat)).font(.bodyText(16,bold:true)).multilineTextAlignment(.leading) }
                                            if entry.source == "task" {
                                                let title = entry.sourceId.flatMap { model.state.item(String($0.prefix(while:{ $0 != "@" })))?.title }
                                                Label(title.map { "Logged from “" + $0 + "”" } ?? "Logged from task",systemImage:"link").font(.bodyText(13)).foregroundStyle(Color.muted)
                                            } else if entry.source == "health" { Text("Apple Health").font(.bodyText(13)).foregroundStyle(Color.muted) }
                                        }
                                        Spacer()
                                        Text(entry.day == Dates.day(model.now) ? Dates.clock(entry.date, model.state.settings.timeFormat) : entry.day.planDate?.label("d MMM") ?? entry.day)
                                            .font(.bodyText(13)).foregroundStyle(Color.muted)
                                    }.padding(14).contentShape(Rectangle())
                                }.buttonStyle(.plain)
                                if entry.id != entries.last?.id { Divider() }
                            }
                        }.surface()
                    }
                }.padding(20).padding(.bottom,58)
            }.background(Color.paper)
                .overlay(alignment:.bottomTrailing) {
                    Button { model.trackLog(t) } label: {
                        Label(t.starterKind == "fitness" ? "Log workout" : "Log " + t.name,systemImage:"plus").font(.bodyText(16,bold:true)).foregroundStyle(.white).padding(.horizontal,18).frame(minHeight:46).background(Color.action,in:Capsule())
                    }.padding(.horizontal,20).padding(.bottom,bar+6).ignoresSafeArea(.keyboard)
                }
            }.task(id:model.changes) { await model.readQuickLogs() }
                .sheet(isPresented:$healthSheet) { TrackHealthSheet(original:t) }
        } else { MissingRecord() }
    }
    private func settings(_ t:Tracker,_ quick:QuickTracker?) -> some View {
        VStack(spacing:0) {
            if let quick { ChoiceRows(t:t,quick:quick); Divider() }
            Button { model.path.append(.trackExcuses(id)) } label: { option("Excused days","calendar.badge.minus","") }
            Divider()
            Button { model.modal = .trackEdit(t) } label: { option("Reminder","bell",t.repeatRule.map { $0.description + " " + $0.times.map { $0.reminderTime(model.state.settings.timeFormat) }.joined(separator:", ") } ?? "Off") }
            if ["period","water","fitness","sleep"].contains(t.starterKind ?? "") {
                Divider()
                Button { healthSheet = true } label: { option("Apple Health","heart",t.healthRead || t.healthWrite ? "On" : "Off") }
            }
        }.surface()
    }
    func metric(_ name:String,_ value:String) -> some View {
        VStack(alignment:.leading,spacing:6) {
            Text(name).font(.bodyText(14)).foregroundStyle(Color.muted)
            LengthText(value).font(.head(22))
        }.frame(maxWidth:.infinity,minHeight:65,maxHeight:.infinity,alignment:.topLeading).padding(14).surface()
    }
    func option(_ name:String,_ icon:String,_ value:String) -> some View {
        HStack { Label(name,systemImage:icon).foregroundStyle(Color.ink); Spacer(); Text(value).foregroundStyle(Color.muted); Image(systemName:"chevron.right") }.padding()
    }
}

struct TrackExcuses:View {
    @Environment(Planner.self) var model
    let id:String
    @State private var all:Bool
    init(id:String) { self.id = id; _all = State(initialValue:id.isEmpty) }
    @State private var start = Date()
    @State private var end = Date()
    @State private var adding = false
    @State private var note = ""
    var body:some View {
        let book = model.state.tracking
        ScrollView {
            VStack(alignment:.leading,spacing:18) {
                PageHeader(back:book.item(id)?.name ?? "Track",title:"Excused days")
                Text("Excused days don’t break streaks or count against goals.").foregroundStyle(Color.muted)
                if id.isEmpty { Label("All trackers",systemImage:"square.grid.2x2").chip(active:true) }
                else { Picker("Applies to",selection:$all) { Text("This tracker").tag(false); Text("All trackers").tag(true) }.pickerStyle(.segmented) }
                DatePicker("Select a day",selection:$start,displayedComponents:.date).datePickerStyle(.graphical).padding(6).surface().onChange(of:start) { _,d in end = d }
                Text("Ranges").sectionLabel()
                ForEach(book.excuses.filter { $0.trackerId == (all ? nil : id) }.sorted { $0.start > $1.start }) { range in
                    HStack {
                        Image(systemName:"calendar.badge.minus")
                        VStack(alignment:.leading) {
                            if !range.note.isEmpty { Text(range.note).font(.bodyText(16,bold:true)) }
                            Text(range.start.dayLabel + (range.start == range.end ? "" : " – " + range.end.dayLabel)).font(.bodyText(14)).foregroundStyle(Color.muted)
                        }
                        Spacer()
                        Button("Remove") { model.send("removeExcuse",["id":range.id],toast:"Excuse removed") }
                    }.padding().surface()
                }
                if adding {
                    VStack {
                        DatePicker("Start",selection:$start,displayedComponents:.date)
                        DatePicker("End",selection:$end,in:start...,displayedComponents:.date)
                        TextField("Note (optional)",text:$note).padding(.vertical)
                        Button {
                            var args:[String:Any] = ["start":Dates.day(start),"end":Dates.day(max(start,end)),"note":note]
                            if !all { args["trackerId"] = id }
                            if model.send("excuseDays",args,toast:"Excused days added") { adding = false; note = "" }
                        } label: { Text("Save range").fullButton() }
                    }.padding().surface()
                } else {
                    Button { adding = true } label: { Label("Add excused days",systemImage:"plus").frame(maxWidth:.infinity,minHeight:48).overlay(RoundedRectangle(cornerRadius:12).stroke(Color.blueInk)) }
                }
            }.padding(20)
        }.background(Color.paper)
    }
}

private enum HistorySpan:String, CaseIterable, Identifiable {
    case week = "Week", month = "Month", year = "Year"
    var id:String { rawValue }
    var component:Calendar.Component {
        switch self { case .week: .weekOfYear; case .month: .month; case .year: .year }
    }
    func interval(_ calendar:Calendar,_ date:Date,_ offset:Int) -> DateInterval {
        let anchor = calendar.date(byAdding:component,value:offset,to:date) ?? date
        return calendar.dateInterval(of:component,for:anchor) ?? DateInterval(start:date,end:date.daysLater(1))
    }
    func heading(_ range:DateInterval) -> String {
        switch self {
        case .week:
            return Dates.span(range.start,range.end.daysLater(-1))
        case .month: return range.start.label("MMMM yyyy")
        case .year: return range.start.label("yyyy")
        }
    }
}

private struct TrackChart:View {
    @Environment(Planner.self) private var model
    let t:Tracker
    let entries:[TrackEntry]
    /// Opens the date of a bar, or its month in a year.
    let open:(String) -> Void
    @Environment(\.dynamicTypeSize) private var textSize
    @State private var span = HistorySpan.week
    @State private var offset = 0
    @State private var selectedField:String
    @State private var option = ""
    @State private var selection:String?
    init(t:Tracker, entries:[TrackEntry], open:@escaping (String) -> Void) {
        self.t = t
        self.entries = entries
        self.open = open
        let first = t.fields.first { !$0.hidden && ["number","scale","count","duration","derived"].contains($0.type) }
        _selectedField = State(initialValue:t.goal == nil ? first?.id ?? "" : t.goal?.fieldId ?? "")
    }
    struct Point:Identifiable {
        let id,label,spoken:String
        let value:Double
        let excused:Bool
        let populated:Bool
    }
    private var field:TrackField? { t.fields.first { $0.id == selectedField } }
    private var range:DateInterval { span.interval(model.calendar,model.now,offset) }
    private var kind:String {
        switch field?.type {
        case "yesNo": return field?.role == "medicationTaken" ? "Taken" : "Yes responses"
        case "time","scale": return "Average"
        case "single","multi": return option.isEmpty ? "Responses" : "Selections"
        case "text": return "Entries with text"
        default: return "Total"
        }
    }
    private var goalLine:Double? {
        guard let goal = t.goal, (goal.fieldId ?? "") == selectedField,
              (goal.period == "day" && span != .year) || (goal.period == "month" && span == .year) else { return nil }
        return field?.convert(goal.target) ?? goal.target
    }
    private func value(_ logs:[TrackEntry]) -> Double {
        guard let field else { return Double(logs.count) }
        let values = logs.compactMap { $0.values.first { $0.fieldId == field.id } }
        guard !values.isEmpty else { return 0 }
        switch field.type {
        case "text": return Double(values.count)
        case "yesNo": return Double(values.filter { $0.value == "true" }.count)
        case "single","multi": return Double(values.filter { option.isEmpty || $0.choices.contains(option) }.count)
        case "time":
            let times = values.compactMap { v -> Double? in
                let parts = v.value.split(separator:":").compactMap { Double($0) }
                guard parts.count == 2 else { return nil }
                return (parts[0] * 60 + parts[1]) * .pi / 720
            }
            let angle = atan2(times.reduce(0){ $0 + sin($1) },times.reduce(0){ $0 + cos($1) })
            return (angle < 0 ? angle + 2 * .pi : angle) * 720 / .pi
        default:
            let numbers = values.compactMap { Double($0.value) }
            let total = numbers.reduce(0,+)
            return field.convert(field.type == "scale" ? total / Double(max(1,numbers.count)) : total)
        }
    }
    private func formatted(_ v:Double) -> String {
        if field?.type == "time" {
            let minutes = Int(v.rounded()) % 1440
            return String(format:"%02d:%02d",minutes/60,minutes%60).reminderTime(model.state.settings.timeFormat)
        }
        if field?.type == "duration" || field?.formula == "elapsed" { return Int(v.rounded()).durationLabel }
        let unit = field?.displayUnit ?? ""
        return v.formatted(.number.precision(.fractionLength(0...1))) + (unit.isEmpty ? "" : " " + unit)
    }
    private func points(in period:DateInterval) -> [Point] {
        let unit:Calendar.Component = span == .year ? .month : .day
        let cal = model.calendar
        let count = cal.dateComponents([unit],from:period.start,to:period.end).value(for:unit) ?? 0
        let grouped = Dictionary(grouping:entries) { String($0.day.prefix(span == .year ? 7 : 10)) }
        let excuses = model.state.tracking.excuses.filter { $0.trackerId == nil || $0.trackerId == t.id }
        let formatter = Dates.format("yyyy-MM-dd")
        let axis = Dates.format(span == .year ? "MMM" : span == .week ? "EEE" : "d")
        let spoken = Dates.format(span == .year ? "MMMM yyyy" : "EEE d MMM")
        return (0..<max(0,count)).compactMap { idx in
            guard let day = cal.date(byAdding:unit,value:idx,to:period.start) else { return nil }
            let id = formatter.string(from:day)
            let logs = grouped[String(id.prefix(span == .year ? 7 : 10))] ?? []
            let until = span == .year ? formatter.string(from:(cal.date(byAdding:.month,value:1,to:day) ?? day).daysLater(-1)) : id
            let excused = excuses.contains { $0.start <= until && $0.end >= id }
            return Point(id:id,label:axis.string(from:day),spoken:spoken.string(from:day),value:value(logs),excused:excused,populated:!logs.isEmpty)
        }
    }
    var body:some View {
        let period = range
        let data = points(in:period)
        VStack(alignment:.leading,spacing:13) {
            HStack {
                Menu {
                    Picker("Field",selection:$selectedField) {
                        Text("Entry count").tag("")
                        ForEach(t.fields) { f in Text(f.name + (f.hidden ? " · Hidden" : "")).tag(f.id) }
                    }
                } label: {
                    HStack(spacing:6) {
                        Text(field?.name ?? "Entry count").font(.head(19)).lineLimit(2)
                        Image(systemName:"chevron.down").font(.caption.bold())
                    }.foregroundStyle(Color.ink)
                }.accessibilityLabel("History field, " + (field?.name ?? "Entry count"))
                Spacer()
                Picker("History period",selection:$span) {
                    ForEach(HistorySpan.allCases) { span in
                        Text(String(span.rawValue.prefix(1))).tag(span).accessibilityLabel(span.rawValue)
                    }
                }.pickerStyle(.segmented).frame(width:120).accessibilityIdentifier("TrackerHistoryPeriod")
            }
            if let field, !field.options.isEmpty {
                Picker("Choice",selection:$option) {
                    Text("All responses").tag("")
                    ForEach(field.options) { item in Text(item.name).tag(item.id) }
                }.pickerStyle(.menu)
            }
            HStack {
                Button { offset -= 1 } label: { Image(systemName:"chevron.left").frame(width:44,height:44) }.accessibilityLabel("Previous " + span.rawValue)
                Spacer()
                Button { offset = 0 } label: { Text(span.heading(period)).font(.bodyText(15,bold:true)).foregroundStyle(Color.ink) }
                    .accessibilityHint("Return to this " + span.rawValue.lowercased())
                Spacer()
                Button { offset += 1 } label: { Image(systemName:"chevron.right").frame(width:44,height:44) }.disabled(offset >= 0).accessibilityLabel("Next " + span.rawValue)
            }
            if t.starterKind == "medication" {
                let ratio = model.adherence(trackerID:t.id,start:period.start,end:period.end.daysLater(-1))
                HStack {
                    VStack(alignment:.leading,spacing:5) {
                        Text("Adherence").sectionLabel()
                        Text("\(ratio.taken) of \(ratio.scheduled) scheduled doses").font(.bodyText(16,bold:true))
                    }
                    Spacer()
                    if ratio.scheduled > 0 {
                        Text((Double(ratio.taken)/Double(ratio.scheduled)).formatted(.percent.precision(.fractionLength(0)))).font(.head(22)).foregroundStyle(t.tint)
                    }
                }
            }
            plot(data)
            if let point = data.first(where:{ $0.id == selection }) {
                Text(point.spoken + " · " + (point.populated ? formatted(point.value) : "No entries") + (point.excused ? " · Excused" : ""))
                    .font(.bodyText(14,bold:true)).foregroundStyle(t.tint)
            } else {
                HStack(spacing:12) {
                    Text(kind + ((field?.displayUnit ?? "").isEmpty ? "" : " · " + (field?.displayUnit ?? "")))
                    Spacer()
                    // The goal is labelled here rather than on the plot, where it collided with gridline labels.
                    if let guide = goalLine {
                        HStack(spacing:5) {
                            GoalDash().stroke(Color.muted,style:StrokeStyle(lineWidth:1,dash:[3,3])).frame(width:14,height:2)
                            Text("Goal " + formatted(guide))
                        }.accessibilityElement(children:.combine)
                    }
                    if data.contains(where: { $0.excused }) { Label("Excused",systemImage:"circle.dashed") }
                }.font(.bodyText(13)).foregroundStyle(Color.muted).lineLimit(1).minimumScaleFactor(0.8)
            }
        }.padding(16).surface()
            .onChange(of:span) { offset = 0; selection = nil }
            .onChange(of:offset) { selection = nil }
            .onChange(of:selectedField) { option = ""; selection = nil }
            .onChange(of:option) { selection = nil }
    }
    private func plot(_ data:[Point]) -> some View {
        let step = span == .month ? 5 : span == .year ? 2 : 1
        // Categorical axes can still draw every value, so thin the labels by index as well.
        let shown = Set(data.enumerated().filter { $0.offset % step == 0 }.map { $0.element.id })
        let labels = data.map(\.id).filter(shown.contains)
        let guide = goalLine
        return Chart {
            ForEach(data) { point in
                BarMark(x:.value("Date",point.id),y:.value(kind,point.value),width:.ratio(0.68))
                    .foregroundStyle(t.tint.opacity(guide.map { point.value < $0 } == true ? 0.38 : 1))
                    .cornerRadius(2)
                    .accessibilityLabel(point.spoken)
                    .accessibilityValue((point.populated ? formatted(point.value) : "No entries") + (point.excused ? ", excused" : ""))
                if point.excused {
                    // Lifted above the baseline so the marker never overlaps the day labels.
                    PointMark(x:.value("Date",point.id),y:.value("Excused",0))
                        .symbol { Image(systemName:"circle.dashed").font(.system(size:span == .month ? 8 : 11)).foregroundStyle(Color.muted) }
                        .offset(y:span == .month ? -6 : -9)
                }
            }
            if let guide {
                RuleMark(y:.value("Goal",guide)).foregroundStyle(Color.muted).lineStyle(StrokeStyle(lineWidth:1,dash:[3,3]))
                    .accessibilityLabel("Goal").accessibilityValue(formatted(guide))
            }
            if let selection { RuleMark(x:.value("Selected",selection)).foregroundStyle(t.tint.opacity(0.4)) }
        }.chartXSelection(value:$selection)
            // A tap opens the date; holding and moving reads the bars one after the other.
            .chartGesture { chart in
                SpatialTapGesture().onEnded { tap in
                    guard let id = chart.value(atX:tap.location.x,as:String.self), id <= Dates.day(model.now) else { return }
                    open(span == .year ? String(id.prefix(7)) : id)
                }.exclusively(before:LongPressGesture(minimumDuration:0.3).sequenced(before:DragGesture(minimumDistance:0))
                    .onChanged { if case let .second(_,drag?) = $0 { chart.selectXValue(at:drag.location.x) } }.onEnded { _ in selection = nil })
            }
            .chartXAxis {
                AxisMarks(values:labels) { axis in
                    if let id = axis.as(String.self),shown.contains(id),let point = data.first(where:{ $0.id == id }) {
                        AxisValueLabel { Text(span == .week && textSize.isAccessibilitySize ? String(point.label.prefix(1)) : point.label).font(.bodyText(11,bold:true)).fixedSize() }
                    }
                }
            }
            .chartYAxis { AxisMarks(position:.trailing,values:.automatic(desiredCount:3)) }
            .frame(height:158)
    }
}

private struct GoalDash:Shape {
    func path(in rect:CGRect) -> Path {
        var path = Path()
        path.move(to:CGPoint(x:rect.minX,y:rect.midY))
        path.addLine(to:CGPoint(x:rect.maxX,y:rect.midY))
        return path
    }
}

private struct TrackCycle:View {
    @Environment(Planner.self) private var model
    let t:Tracker
    let p:TrackProgress
    let entries:[TrackEntry]
    @State private var span = HistorySpan.month
    @State private var offset = 0
    @State private var chosen:Date?
    private var selected:Date { chosen ?? model.now }
    private var period:DateInterval { span.interval(model.calendar,model.now,offset) }
    private var grid:[Date] {
        let cal = model.calendar
        let begin = cal.dateInterval(of:.weekOfYear,for:period.start)?.start ?? period.start
        let last = period.end.daysLater(-1)
        let end = cal.dateInterval(of:.weekOfYear,for:last)?.end ?? period.end
        let length = cal.dateComponents([.day],from:begin,to:end).day ?? 7
        return (0..<max(length,7)).map { begin.daysLater($0) }
    }
    private var flowDays:Set<String> {
        let id = t.fields.first { $0.role == "periodFlow" }?.id ?? "flow"
        return Set(entries.compactMap { entry -> String? in
            let flow = entry.values.first { $0.fieldId == id }?.choices.first
            return ["light","medium","heavy"].contains(flow ?? "") ? entry.day : nil
        })
    }
    private func cycleDay(_ days:Set<String>) -> Int? {
        let latest = days.sorted().reversed().first { key in
            guard let day = key.planDate else { return false }
            return !days.contains(Dates.day(day.daysLater(-1))) && !days.contains(Dates.day(day.daysLater(-2)))
        }
        guard let start = latest?.planDate, let elapsed = model.calendar.dateComponents([.day],from:start,to:model.now).day,elapsed >= 0 else { return nil }
        return elapsed+1
    }
    var body:some View {
        let days = flowDays
        let dates = grid
        let today = Dates.day(model.now)
        let selectedKey = Dates.day(selected)
        let matches = entries.filter { $0.day == selectedKey }
        VStack(alignment:.leading,spacing:14) {
            if let n = cycleDay(days) {
                Text("Day \(n)" + (p.cycle.map { " of ~\($0.average) · Estimate" } ?? ""))
                    .font(.bodyText(17)).foregroundStyle(Color.muted)
            }
            VStack(alignment:.leading,spacing:12) {
                HStack {
                    Text(span.heading(period)).sectionLabel()
                    Spacer()
                    Button("Today") { chosen = nil; offset = 0 }.font(.bodyText(14,bold:true))
                }
                HStack {
                    Button { offset -= 1 } label: { Image(systemName:"chevron.left").frame(width:42,height:42) }
                        .accessibilityLabel("Previous " + span.rawValue)
                    Picker("Cycle calendar",selection:$span) {
                        Text("Week").tag(HistorySpan.week); Text("Month").tag(HistorySpan.month)
                    }.pickerStyle(.segmented)
                    Button { offset += 1 } label: { Image(systemName:"chevron.right").frame(width:42,height:42) }
                        .accessibilityLabel("Next " + span.rawValue)
                }
                LazyVGrid(columns:Array(repeating:GridItem(.flexible(),spacing:5),count:7),spacing:5) {
                    ForEach(Array(dates.prefix(7).enumerated()),id:\.offset) { _, day in
                        Text(day.label("EEEEE")).font(.bodyText(12,bold:true)).foregroundStyle(Color.muted)
                    }
                    ForEach(dates,id:\.self) { day in
                        let key = Dates.day(day)
                        dateButton(day,key:key,logged:days.contains(key),active:key == selectedKey,today:key == today)
                    }
                }
                Divider()
                legend("Logged period",t.tint,false)
                if let c = p.cycle {
                    legend("Fertile window · Estimate · " + short(c.fertileStart) + " – " + short(c.fertileEnd),.plum,true)
                    legend("Next period · Estimate · " + short(c.earliest) + (c.latest == c.earliest ? "" : " – " + short(c.latest)),t.tint,true)
                    Text("Estimated ovulation · " + short(c.ovulation)).font(.bodyText(13)).foregroundStyle(Color.muted)
                } else { Text("Log three period starts for an estimate.").font(.bodyText(14)).foregroundStyle(Color.muted) }
            }.padding(16).surface()
            Text((selectedKey == today ? "Today · " : "") + selected.label("d MMM yyyy")).sectionLabel()
            VStack(spacing:0) {
                ForEach(matches) { entry in
                    Button { model.modal = .trackLog(LogContext(tracker:t,entry:entry)) } label: {
                        HStack {
                            Text(t.summary(entry.values,model.state.settings.timeFormat)).foregroundStyle(Color.ink).multilineTextAlignment(.leading)
                            Spacer()
                            Image(systemName:"pencil")
                        }.padding(14)
                    }
                    Divider()
                }
                if selectedKey <= today {
                    Button {
                        let time = model.calendar.dateComponents([.hour,.minute],from:model.now)
                        let stamp = model.calendar.date(bySettingHour:time.hour ?? 12,minute:time.minute ?? 0,second:0,of:selected) ?? selected
                        model.modal = .trackLog(LogContext(tracker:t,initialDate:min(stamp,model.now)))
                    } label: {
                        Label("Log flow for " + selected.label("d MMM"),systemImage:"plus").font(.bodyText(16,bold:true)).frame(maxWidth:.infinity,minHeight:52)
                    }
                } else { Text("You can log this day when it arrives.").foregroundStyle(Color.muted).padding() }
            }.surface()
            Label("Estimates only. Not medical or contraception advice.",systemImage:"info.circle")
                .font(.bodyText(14)).foregroundStyle(Color.muted)
        }.onChange(of:span) { offset = 0; chosen = nil }
            .onChange(of:offset) { _,value in chosen = value == 0 ? nil : period.start }
    }
    private func dateButton(_ day:Date,key:String,logged:Bool,active:Bool,today:Bool) -> some View {
        let fertile = p.cycle.map { key >= $0.fertileStart && key <= $0.fertileEnd } == true
        let expected = p.cycle.map { key >= $0.earliest && key <= $0.latest } == true
        let border:Color = active || today ? .blueInk : fertile ? .plum : expected ? t.tint : .line
        let fill:Color = logged ? t.tint.opacity(0.36) : active ? .wash : fertile ? Color.plum.opacity(0.10) : .paper
        let label = (logged ? "Logged period. " : "") + (fertile ? "Estimated fertile window. " : "") + (expected ? "Estimated period." : "")
        return Button { chosen = day } label: {
            Text(day.label("d")).font(.bodyText(14,bold:active || today)).frame(maxWidth:.infinity,minHeight:39)
                .foregroundStyle(active ? Color.blueInk : Color.ink)
                .background(fill,in:RoundedRectangle(cornerRadius:8))
                .overlay(RoundedRectangle(cornerRadius:8).stroke(border,style:StrokeStyle(lineWidth:active ? 2 : 0.9,dash:(fertile || expected) && !active ? [3,3] : [])))
        }.buttonStyle(.plain).opacity(period.contains(day) ? 1 : 0.55)
            .accessibilityLabel(day.label("EEEE d MMMM yyyy"))
            .accessibilityValue((today ? "Today. " : "") + label)
            .accessibilityAddTraits(active ? .isSelected : [])
    }
    private func legend(_ label:String,_ tint:Color,_ estimate:Bool) -> some View {
        HStack(spacing:9) {
            RoundedRectangle(cornerRadius:3).fill(tint.opacity(estimate ? 0.10 : 0.43))
                .overlay(RoundedRectangle(cornerRadius:3).stroke(tint,style:StrokeStyle(lineWidth:1,dash:estimate ? [3,3] : []))).frame(width:13,height:13)
            Text(label).font(.bodyText(13)).foregroundStyle(Color.muted)
        }
    }
    private func short(_ key:String) -> String { key.planDate?.label("d MMM") ?? key }
}
