import SwiftUI

struct LoadChart: View {
    @Environment(Planner.self) var model
    let report:PlanReport
    let selected:Date
    var choose:(Date)->Void
    @State private var target:String?
    @State private var move:PlanEvent?
    @State private var destination = ""
    /// Only the actual current date gets the row tint. It used to follow `selected`, which the week arrows
    /// move by 7 days, so the same weekday looked like "today" in every other week.
    static func isToday(_ day:String, now:Date) -> Bool { day == Dates.day(now) }
    var maximum: CGFloat { CGFloat(max(60,report.days.map { max($0.capacity,$0.minutes) }.max() ?? 60)) * 1.15 }
    var body: some View {
        VStack(spacing:0) {
            ForEach(report.days) { day in
                let date = day.date.planDate ?? selected
                let over = day.over
                VStack(alignment:.leading,spacing:5) {
                    Button { choose(date) } label: {
                        HStack(spacing:10) {
                            VStack(alignment:.leading,spacing:3) {
                                Text(date.label("EEE d")).font(.bodyText(16,bold:true)).multilineTextAlignment(.leading)
                                if day.deadlines > 0 { Label("\(day.deadlines)",systemImage:"flag").font(.bodyText(12)) }
                            }.frame(width:67,alignment:.leading)
                            GeometryReader { geo in
                                let unit = geo.size.width / maximum
                                ZStack(alignment:.leading) {
                                    Capsule().fill(Color.tray).frame(height:7)
                                    Capsule().fill(over ? Color.signal : day.isClosed ? Color.muted : Color.action).frame(width:unit*CGFloat(day.minutes),height:7)
                                    Capsule().fill(Color.action).frame(width:unit*CGFloat(min(day.capacity,day.minutes)),height:7)
                                    Rectangle().fill(Color.muted).frame(width:1,height:20).offset(x:unit*CGFloat(day.capacity))
                                }.frame(height:9)
                            }.frame(height:10)
                            LengthText(day.minutes == 0 ? (day.isClosed ? "Closed" : "Free") : day.minutes.durationLabel).monospacedDigit().multilineTextAlignment(.trailing).frame(width:74,alignment:.trailing)
                                .foregroundStyle(over ? Color.signal : Color.ink)
                        }.frame(minHeight:44).contentShape(Rectangle())
                    }.foregroundStyle(Self.isToday(day.date,now:model.now) ? Color.blueInk : Color.ink)
                    .accessibilityValue(Self.isToday(day.date,now:model.now) ? "Today" : "")
                    if over { Label(day.load,systemImage:"exclamationmark.triangle").accessibilityLabel(day.load.inWords).font(.bodyText(13,bold:true)).foregroundStyle(Color.signal).frame(maxWidth:.infinity,alignment:.trailing) }
                    else if day.isClosed && day.minutes > 0 { Label(day.load,systemImage:"moon.zzz").accessibilityLabel(day.load.inWords).font(.bodyText(13,bold:true)).foregroundStyle(Color.muted).frame(maxWidth:.infinity,alignment:.trailing) }
                    let blocks = day.events.filter { $0.block != nil }
                    if !blocks.isEmpty {
                        ScrollView(.horizontal,showsIndicators:false) {
                            HStack {
                                ForEach(blocks) { event in
                                    if event.locked {
                                        // Locked Private work: untitled, not movable; tap starts the Private lock.
                                        Button { Task { await model.unlock() } } label: {
                                            Label(event.minutes.durationLabel,systemImage:"lock")
                                                .font(.bodyText(13,bold:true)).foregroundStyle(Color.muted)
                                                .padding(.horizontal,10).padding(.vertical,6).background(Color.tray,in:Capsule())
                                        }.accessibilityLabel("Private task")
                                    } else {
                                        Button { model.modal = .block(event.taskId,event.block!,event.occurrenceId) } label: {
                                            HStack(spacing:6) {
                                                Text(event.chipStart(model.state.settings.timeFormat)).font(.bodyText(13)).monospacedDigit().foregroundStyle(Color.muted)
                                                if !event.blockedBy.isEmpty { Image(systemName:"link").accessibilityLabel("Blocked by \(event.blockedBy.count)") }
                                                Text(model.state.item(event.taskId)?.title ?? "Work")
                                            }.font(.bodyText(13,bold:true)).padding(.horizontal,10).padding(.vertical,6).background(Color.paper,in:Capsule())
                                        }.draggable(event.id)
                                    }
                                }
                            }
                        }
                    }
                }.padding(.horizontal,14).padding(.vertical,7)
                .background(target == day.date || Self.isToday(day.date,now:model.now) ? Color.wash : Color.clear)
                .dropDestination(for:String.self) { values,_ in
                    guard let key = values.first else { return false }
                    if key.hasPrefix("unscheduled:") {
                        let id = String(key.dropFirst("unscheduled:".count))
                        guard model.state.item(id) != nil else { return false }
                        model.modal = .block(id,WorkBlock(date:day.date,time:"09:00"),nil)
                        return true
                    }
                    guard let event = report.days.flatMap(\.events).first(where:{$0.id == key}), event.block != nil, !event.locked else { return false }
                    destination = day.date
                    if event.occurrenceId != nil { move = event } else { reschedule(event,"all") }
                    return true
                } isTargeted: { target = $0 ? day.date : nil }
                if day.id != report.days.last?.id { Divider() }
            }
        }.clipShape(RoundedRectangle(cornerRadius:12)).surface()
        .confirmationDialog("Change repeating task",isPresented:Binding(get:{move != nil},set:{if !$0 {move = nil}}),titleVisibility:.visible,presenting:move) { event in
            Button("This one") { reschedule(event,"one") }
            Button("This and future") { reschedule(event,"future") }
            Button("All") { reschedule(event,"all") }
        }
        HStack { Label("Work blocks",systemImage:"square.fill").foregroundStyle(Color.blueInk); Spacer(); Label("Capacity",systemImage:"line.diagonal"); Spacer(); Label("Deadlines",systemImage:"flag") }.font(.bodyText(12)).foregroundStyle(Color.muted)
    }
    func reschedule(_ event:PlanEvent,_ scope:String) {
        guard !event.locked, var block = event.block else { return }
        block.date = destination; block.epochMillis = nil
        var args:[String:Any] = ["id":event.taskId,"block":block.payload,"scope":scope]
        args["occurrenceId"] = event.occurrenceId
        if model.send("editBlock",args,toast:"Block moved"), model.state.item(event.taskId)?.warning == true {
            model.error = "This work starts before a prerequisite is scheduled to finish."
        }
    }
}

struct MonthGrid: View {
    @Environment(Planner.self) var model
    let report:PlanReport
    @Binding var filter:String
    let selected:Date
    var choose:(Date)->Void
    /// Commitments that don't repeat: work blocks and deadlines, timed or all-day (an all-day deadline is
    /// still a one-off commitment that day; it used to be left out, so e.g. a day whose only item was an
    /// all-day deadline looked empty).
    static func oneOffCommitments(_ day:PlanDay) -> Int {
        day.events.filter { $0.occurrenceId == nil }.count
    }
    /// "All" filter density: up to three filled dots for one-off commitments. A day holding only repeating
    /// items gets one hollow ring instead, so routine-only days don't look empty, yet daily repeats can't
    /// saturate every cell with three dots and hide the real load.
    static func allDensity(_ day:PlanDay) -> (filled:Int, routineOnly:Bool) {
        let oneOff = oneOffCommitments(day)
        return (min(3,oneOff), oneOff == 0 && day.events.contains { $0.occurrenceId != nil })
    }
    /// Overdue deadlines due on this day (locked Private ones included, untitled).
    func overdue(_ day:PlanDay) -> Int {
        let ids = Set((day.events + report.overdue.filter { $0.start.date == day.date })
            .filter { $0.kind == "deadline" && !$0.done && $0.start.overdue(at:model.now) }.map(\.id))
        return ids.count
    }
    var body: some View {
        let cal = model.calendar
        let first = report.days.first?.date.planDate ?? selected
        let offset = (cal.component(.weekday,from:first)-cal.firstWeekday+7)%7
        ScrollView(.horizontal,showsIndicators:false) {
            HStack {
                ForEach(["All","Deadlines","Recurring","Done"],id:\.self) { option in
                    Button(option) { filter = option }.font(.bodyText(14,bold:true)).padding(.horizontal,14).frame(height:40)
                        .foregroundStyle(filter == option ? Color.white : Color.ink).background(filter == option ? Color.action : Color.sheet,in:Capsule())
                }
            }
        }
        LazyVGrid(columns:Array(repeating:GridItem(.flexible(),spacing:0),count:7),spacing:0) {
            ForEach(0..<7,id:\.self) { n in
                Text(cal.shortWeekdaySymbols[(cal.firstWeekday-1+n)%7]).font(.bodyText(12,bold:true)).frame(maxWidth:.infinity,minHeight:32).background { Rectangle().fill(Color.tray) }
            }
            ForEach(7..<(7+offset),id:\.self) { _ in Color.clear.frame(height:65) }
            ForEach(report.days) { day in
                let date = day.date.planDate ?? selected
                let today = day.date == Dates.day(model.now)
                let recurring = day.events.filter { $0.occurrenceId != nil }.count
                let oneOff = Self.oneOffCommitments(day)
                let late = overdue(day)
                // DESIGN Month density cell: up to three ink density dots for the filter's measure.
                // "All" counts one-off commitments (see allDensity): daily repeating items would otherwise fill
                // every cell with three dots and hide the real load. They have their own "Recurring" filter.
                let all = Self.allDensity(day)
                let units = filter == "Deadlines" ? day.deadlines : filter == "Done" ? day.completed : filter == "Recurring" ? recurring : all.filled
                Button { choose(date) } label: {
                    VStack(spacing:4) {
                        Text(date.label("d")).font(.bodyText(14,bold:true)).monospacedDigit().frame(width:30,height:30)
                            .foregroundStyle(today ? Color.blueInk : Color.ink)
                            .overlay { if today { Circle().stroke(Color.blueInk,lineWidth:1.5) } }
                        HStack(spacing:3) {
                            ForEach(0..<min(3,units),id:\.self) { _ in Circle().fill(Color.ink).frame(width:5,height:5) }
                            if filter == "All" && all.routineOnly { Circle().stroke(Color.muted,lineWidth:1).frame(width:5,height:5) }
                        }.frame(height:6)
                        HStack(spacing:2) {
                            if late > 0 {
                                Circle().fill(Color.signal).frame(width:6,height:6)
                                Text("\(late)").font(.bodyText(10,bold:true)).monospacedDigit().foregroundStyle(Color.signal)
                            }
                        }.frame(height:13)
                    }.frame(maxWidth:.infinity,minHeight:65)
                    .background(day.date == Dates.day(selected) ? Color.wash : Color.clear)
                    .overlay(Rectangle().stroke(Color.line,lineWidth:0.5))
                }.accessibilityLabel("\(date.label("EEEE d MMMM"))\(today ? ", today" : ""), \(oneOff) one-off and \(recurring) recurring, \(day.deadlines) deadlines, \(day.completed) done" + (late > 0 ? ", \(late) overdue" : ""))
            }
        }.clipShape(RoundedRectangle(cornerRadius:12)).surface()
        if let day = report.days.first(where:{$0.date == Dates.day(selected)}) {
            VStack(alignment:.leading) {
                HStack { Text(selected.label("EEE d MMM")).font(.head(19)); Spacer(); Button("Open day") { choose(selected) } }
                ForEach(day.events) { EventRow(event:$0) }
            }.padding(14).surface()
        }
    }
}

struct UnscheduledTray: View {
    @Environment(Planner.self) var model
    let ids:[String]
    var body: some View {
        if !ids.isEmpty {
            VStack(alignment:.leading,spacing:4) {
                Text("Unscheduled · \(ids.count)").sectionLabel().padding(.horizontal,12)
                ForEach(ids,id:\.self) { id in
                    if let item = model.state.item(id) {
                        HStack {
                            TaskLine(item:item,wash:false)
                            Button { model.modal = .schedule([id]) } label: { Image(systemName:"calendar.badge.plus").frame(width:44,height:44) }
                                .accessibilityLabel("Schedule \(item.title)")
                        }.background(model.selecting && model.selected.contains(id) ? Color.wash : Color.clear).draggable("unscheduled:" + id)
                    }
                }
            }.padding(.vertical,14).padding(.horizontal,4).background(Color.tray,in:RoundedRectangle(cornerRadius:14))
        }
    }
}
