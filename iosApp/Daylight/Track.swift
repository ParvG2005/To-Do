import SwiftUI
import Charts

struct TrackScreen: View {
    @Environment(Planner.self) var model
    @Environment(\.dynamicTypeSize) var size
    var body: some View {
        let book = model.state.tracking
        ScrollView {
            VStack(alignment:.leading,spacing:20) {
                HStack {
                    Text("Track").font(.head())
                    Spacer()
                    Menu {
                        Button("New tracker",systemImage:"plus") { model.modal = .trackStart }
                        Button("Excuse all trackers",systemImage:"calendar.badge.minus") { model.path.append(.trackExcuses("")) }
                        Button("Archived",systemImage:"archivebox") { model.path.append(.archive) }
                        Button("Settings",systemImage:"gearshape") { model.path.append(.settings) }
                        HistoryButtons()
                    } label: { Image(systemName:"slider.horizontal.3").frame(width:44,height:44) }.accessibilityLabel("Tracker settings")
                }
                if book.active.isEmpty {
                    VStack(spacing:14) {
                        Image(systemName:"chart.line.uptrend.xyaxis").font(.title).foregroundStyle(Color.blueInk)
                            .frame(width:64,height:64).background(Color.wash,in:Circle())
                        Text("What would you like to track?").font(.head(24))
                        Text("Start with a daily habit or build your own tracker.").foregroundStyle(Color.muted)
                    }.multilineTextAlignment(.center).frame(maxWidth:.infinity).padding(.vertical,36).surface()
                } else {
                    Text("Today").sectionLabel()
                    LazyVGrid(columns:Array(repeating:GridItem(.flexible(),spacing:12),count:size.isAccessibilitySize ? 1 : 2),spacing:12) {
                        ForEach(book.active) { t in
                            if let p = book.stats(t.id) { TrackerTile(t:t,p:p) }
                        }
                    }
                    let goals = book.active.filter { !$0.locked && $0.goal != nil }
                    if !goals.isEmpty {
                        Text("This week").sectionLabel()
                        VStack(spacing:0) {
                            ForEach(goals) { t in
                                Button { model.path.append(.tracker(t.id)) } label: {
                                    HStack {
                                        Text(t.name).font(.bodyText(15,bold:true))
                                        if let p = book.stats(t.id) {
                                            Text(t.goal?.period == "week" ? "· " + t.amount(p.total) + " of " + t.amount(t.goal?.target ?? 0) : "· \(p.streak) in a row").font(.bodyText(14))
                                        }
                                        Spacer()
                                        let first = model.calendar.dateInterval(of:.weekOfYear,for:model.now)?.start ?? model.now
                                        let days = (0..<7).map { Dates.day(first.daysLater($0)) }
                                        let marks = book.weekMarks(t,days:days,today:Dates.day(model.now))
                                        WeekDots(marks:marks,tint:t.tint)
                                            .accessibilityElement(children:.ignore)
                                            .accessibilityLabel(weekSummary(marks,days:days))
                                    }.padding(14).contentShape(Rectangle())
                                }.buttonStyle(.plain)
                                if t.id != goals.last?.id { Divider() }
                            }
                        }.surface()
                    }
                }
                Button { model.modal = .trackStart } label: {
                    Label("New tracker",systemImage:"plus").font(.bodyText(16,bold:true)).frame(maxWidth:.infinity,minHeight:50)
                        .overlay(RoundedRectangle(cornerRadius:12).stroke(Color.line,style:StrokeStyle(lineWidth:1,dash:[4,4])))
                }
            }.padding(20)
        }.background(Color.paper)
    }
    private func weekSummary(_ marks:[TrackDayMark],days:[String]) -> String {
        let met = marks.filter { $0 == .met }.count
        let logged = marks.filter { $0 == .met || $0 == .logged }.count
        return "This week: goal met on \(met) of \(days.count) days, logged on \(logged)"
    }
}

/// Filled = goal met, tinted ring = logged but goal not met, dashed = excused, grey = nothing logged.
private struct WeekDots: View {
    let marks:[TrackDayMark], tint:Color
    var body: some View {
        HStack(spacing:3) {
            ForEach(Array(marks.enumerated()),id:\.offset) { _, mark in
                switch mark {
                case .met: Circle().fill(tint).frame(width:8,height:8)
                case .logged: Circle().strokeBorder(tint,lineWidth:1.5).frame(width:8,height:8)
                case .excused: Circle().strokeBorder(Color.muted,style:StrokeStyle(lineWidth:1,dash:[2,1.5])).frame(width:8,height:8)
                case .empty: Circle().fill(Color.line).frame(width:8,height:8)
                }
            }
        }
    }
}

private struct TrackRing: View {
    let t:Tracker, p:TrackProgress
    var body: some View {
        if let goal = t.goal {
            ZStack {
                Circle().stroke(Color.line,lineWidth:4)
                Circle().trim(from:0,to:min(1,max(0,p.total/max(0.001,goal.target)))).stroke(t.tint,style:StrokeStyle(lineWidth:4,lineCap:.round))
                    .rotationEffect(.degrees(-90)).animation(.easeInOut(duration:0.25),value:p.total)
                if p.met { Image(systemName:"checkmark").foregroundStyle(t.tint) }
                else { Text(Tracker.ringLabel(p.total,field:t.targetField)).font(.bodyText(12,bold:true)).minimumScaleFactor(0.6).lineLimit(1).padding(4) }
            }.frame(width:38,height:38).accessibilityLabel(t.amount(p.total) + " of " + t.amount(goal.target))
        } else { Image(systemName:t.icon).foregroundStyle(t.tint).frame(width:32,height:32) }
    }
}

private struct TrackerTile: View {
    @Environment(Planner.self) var model
    let t:Tracker, p:TrackProgress
    var body: some View {
        VStack(alignment:.leading,spacing:8) {
            HStack {
                Image(systemName:t.icon).font(.title3).foregroundStyle(t.locked ? Color.muted : t.tint)
                Spacer()
                if !t.locked {
                    Button { model.trackLog(t,quick:true) } label: {
                        Text(t.quickIncrement ? "+1" : "+ Log").chip(active:true).frame(minHeight:44)
                    }.accessibilityLabel("Log " + t.name)
                }
            }
            Spacer(minLength:4)
            Button {
                if t.locked { Task { if await model.unlock() { model.path.append(.tracker(t.id)) } } }
                else { model.path.append(.tracker(t.id)) }
            } label: {
                HStack(spacing:10) {
                    if t.goal != nil { TrackRing(t:t,p:p) }
                    VStack(alignment:.leading,spacing:4) {
                        Text(model.state.tracking.displayName(t)).font(.bodyText(17,bold:true)).lineLimit(1).minimumScaleFactor(0.75)
                        if !t.locked {
                            if let g = t.goal { Text(t.amount(p.total) + " / " + t.amount(g.target)).font(.bodyText(13)).foregroundStyle(Color.muted).lineLimit(1).minimumScaleFactor(0.7) }
                            else { Text("\(p.todayCount) today").font(.bodyText(14)).foregroundStyle(Color.muted).lineLimit(1).minimumScaleFactor(0.7) }
                        }
                    }
                }.frame(maxWidth:.infinity,minHeight:50,alignment:.leading).contentShape(Rectangle())
            }.buttonStyle(.plain)
        }.padding(14).frame(maxWidth:.infinity,minHeight:148,alignment:.leading).surface()
            .contextMenu { if !t.locked { Button("Log entry") { model.trackLog(t) }; Button("Edit tracker") { model.modal = .trackEdit(t) } } }
    }
}

struct TrackerCheckIns: View {
    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(Planner.self) var model
    var body: some View {
        let book = model.state.tracking
        let due = book.active.filter { book.stats($0.id)?.due == true }
        if !due.isEmpty {
            VStack(alignment:.leading,spacing:12) {
                Text("Check-ins").sectionLabel()
                ScrollView(.horizontal) {
                    HStack(spacing:10) {
                        ForEach(due) { t in
                            if let p = book.stats(t.id) {
                                HStack(spacing:12) {
                                    TrackRing(t:t,p:p)
                                    VStack(alignment:.leading) {
                                        Text(book.displayName(t)).font(.bodyText(15,bold:true)).lineLimit(1)
                                        if !t.locked { Text(t.goal == nil ? "\(p.todayCount) today" : t.amount(p.total) + " / " + t.amount(t.goal?.target ?? 0)).font(.bodyText(13)).foregroundStyle(Color.muted) }
                                    }
                                }.padding(12).frame(minWidth:sizeClass == .regular ? 225 : nil,alignment:.leading).surface().contentShape(Rectangle())
                                    .onTapGesture { model.trackLog(t,quick:true) }
                                    .onLongPressGesture { model.trackLog(t) }
                                    .accessibilityElement(children:.combine).accessibilityAddTraits(.isButton)
                                    .accessibilityAction { model.trackLog(t,quick:true) }
                                    .accessibilityAction(named:"Log entry") { model.trackLog(t) }
                            }
                        }
                    }.padding(1)
                }.scrollIndicators(.hidden)
                ForEach(due.filter { !$0.locked && $0.starterKind == "medication" }) { t in
                    DoseRows(t:t)
                }
            }
        }
    }
}

struct DoseRows: View {
    @Environment(Planner.self) var model
    let t:Tracker
    var body: some View {
        VStack(spacing:0) {
            ForEach(model.state.tracking.stats(t.id)?.doses ?? []) { dose in
                HStack {
                    VStack(alignment:.leading) { Text(t.name); Text(dose.time.reminderTime(model.state.settings.timeFormat)).foregroundStyle(Color.muted) }
                    Spacer()
                    if let taken = dose.taken { Text(taken ? "Taken" : "Skipped").chip(active:taken) }
                    else {
                        Button("Taken") { record(dose,true) }.buttonStyle(.borderedProminent)
                        Button("Skipped") { record(dose,false) }.buttonStyle(.bordered)
                    }
                }.font(.bodyText(14,bold:true)).padding(12)
            }
        }.surface()
    }
    func record(_ dose:TrackProgress.Dose,_ taken:Bool) {
        let values = t.fields.compactMap { f -> TrackValue? in
            if f.role == "medicationTaken" { return TrackValue(fieldId:f.id,value:String(taken)) }
            if f.role == "scheduledTime" { return TrackValue(fieldId:f.id,value:dose.time) }
            return f.defaultValue.map { TrackValue(fieldId:f.id,value:$0) }
        }
        if t.fields.contains(where:{ f in f.required && !f.hidden && !values.contains { $0.fieldId == f.id } }) {
            model.modal = .trackLog(LogContext(tracker:t,occurrenceId:dose.id,alertId:dose.alertId,prefills:values))
        } else {
            model.send("logEntry",["trackerId":t.id,"occurrenceId":dose.id,"alertId":dose.alertId,"values":values.map(\.payload)],toast:"Dose logged")
        }
    }
}

struct TrackerTaskLink: View {
    @Environment(Planner.self) var model
    let taskId:String
    var body: some View {
        let book = model.state.tracking
        let link = book.links.first { $0.taskId == taskId }
        if !book.active.isEmpty || link != nil {
            Menu {
                ForEach(book.active) { t in
                    Button(t.name,systemImage:t.icon) {
                        Task {
                            if t.locked, !(await model.unlock()) { return }
                            guard let current = model.state.tracking.item(t.id), !current.locked else { return }
                            let values = model.state.tracking.links.first { $0.taskId == taskId && $0.trackerId == t.id }?.values ?? []
                            model.modal = .trackLog(LogContext(tracker:current,taskId:taskId,prefills:values))
                        }
                    }
                }
                if let link {
                    Button("Remove link",role:.destructive) {
                        Task {
                            if book.item(link.trackerId)?.locked == true, !(await model.unlock()) { return }
                            model.send("linkTracker",["taskId":taskId],toast:"Link removed")
                        }
                    }
                }
            } label: {
                HStack {
                    Label("Tracker",systemImage:"chart.line.uptrend.xyaxis")
                    Spacer()
                    if let link, let t = book.item(link.trackerId) { Text(t.locked ? "Private tracker" : t.active ? t.name : "Tracker unavailable") }
                    else { Text("Link tracker") }
                    Image(systemName:"chevron.up.chevron.down")
                }.padding().surface()
            }.disabled(model.isArchived)
        }
    }
}

struct TrackerArchive: View {
    @Environment(Planner.self) var model
    var body: some View {
        let items = model.state.tracking.trackers.filter { $0.archived && $0.deletedAt == nil }
        if !items.isEmpty {
            Text("Trackers").sectionLabel()
            ForEach(items) { item in
                HStack {
                    Label(item.name,systemImage:item.icon)
                    Spacer()
                    if item.locked { Button("Unlock") { Task { await model.unlock() } } }
                    else { Button("Unarchive") {
                        var t = item
                        t.archived = false
                        model.send("saveTracker",["tracker":t.payload],toast:"Tracker restored")
                    } }
                }.padding().surface()
            }
        }
    }
}
