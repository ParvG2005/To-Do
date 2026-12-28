import SwiftUI
import Charts

struct TrackScreen: View {
    @Environment(Planner.self) var model
    @Environment(\.dynamicTypeSize) var size
    var body: some View {
        let book = model.state.tracking, active = model.favouritesFirst(book.active)
        let quick = Dictionary((model.quickLogs ?? []).map { ($0.trackerId,$0) }) { a,_ in a }
        ScrollView {
            VStack(alignment:.leading,spacing:20) {
                TitleBar(words:"Track") { Text("Track").font(.head()) } actions: {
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
                        // Known in a moment, and then in the right order at once.
                        if model.quickLogs != nil {
                            ForEach(active) { t in
                                if let p = book.stats(t.id) { TrackerTile(t:t,p:p,quick:quick[t.id]) }
                            }
                        }
                    }
                    let goals = active.filter { !$0.locked && $0.goal != nil }
                    if !goals.isEmpty {
                        Text("This week").sectionLabel()
                        VStack(spacing:0) {
                            ForEach(goals) { t in
                                Button { model.path.append(.tracker(t.id)) } label: {
                                    HStack {
                                        Text(t.name).font(.bodyText(15,bold:true))
                                        if let p = book.stats(t.id) {
                                            LengthText(t.goal?.period == "week" ? "· " + t.progressText(p.total) : "· \(p.streak) in a row").font(.bodyText(14))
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
        }.background(Color.paper).task(id:model.changes) { await model.readQuickLogs() }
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

/// How far along, as a shape only: the amount is written beside it.
private struct TrackRing: View {
    @Environment(\.accessibilityReduceMotion) private var still
    let t:Tracker, p:TrackProgress
    var size:CGFloat = 38
    var body: some View {
        if let goal = t.goal {
            let line:CGFloat = size < 30 ? 3 : 4
            ZStack {
                Circle().stroke(Color.line,lineWidth:line)
                Circle().trim(from:0,to:min(1,max(0,p.total/max(0.001,goal.target)))).stroke(t.tint,style:StrokeStyle(lineWidth:line,lineCap:.round))
                    .rotationEffect(.degrees(-90)).animation(still ? nil : .easeInOut(duration:0.25),value:p.total)
                if p.met { Image(systemName:"checkmark").font(.system(size:size*0.42,weight:.semibold)).foregroundStyle(t.tint).accessibilityLabel("Goal met") }
            }.frame(width:size,height:size)
        } else { Image(systemName:t.icon).foregroundStyle(t.tint) }
    }
}

private struct TrackerTile: View {
    @Environment(Planner.self) var model
    let t:Tracker, p:TrackProgress, quick:QuickTracker?
    var body: some View {
        VStack(alignment:.leading,spacing:8) {
            Button {
                if t.locked { Task { if await model.unlock() { model.path.append(.tracker(t.id)) } } }
                else { model.path.append(.tracker(t.id)) }
            } label: {
                VStack(alignment:.leading,spacing:12) {
                    HStack(spacing:8) {
                        Image(systemName:t.icon).font(.title3).foregroundStyle(t.locked ? Color.muted : t.tint)
                        if quick?.favorite == true { Image(systemName:"star.fill").iconFont(12).foregroundStyle(Color.muted) }
                        Spacer()
                        if !t.locked { Image(systemName:"chevron.right").iconFont(12,weight:.semibold).foregroundStyle(Color.muted) }
                    }
                    HStack(spacing:10) {
                        if t.goal != nil { TrackRing(t:t,p:p) }
                        VStack(alignment:.leading,spacing:4) {
                            Text(model.state.tracking.displayName(t)).font(.bodyText(17,bold:true)).lineLimit(1).minimumScaleFactor(0.75)
                            if !t.locked { Text(progress).font(.bodyText(13)).foregroundStyle(Color.muted).lineLimit(1).minimumScaleFactor(0.7) }
                        }
                    }
                }.frame(maxWidth:.infinity,minHeight:50,alignment:.leading).contentShape(Rectangle())
            }.buttonStyle(.plain).accessibilityElement(children:.ignore).accessibilityAddTraits(.isButton).accessibilityLabel(spoken).accessibilityValue(standing)
            Spacer(minLength:0)
            if let quick, !t.locked { LogButtons(t:t,quick:quick,tile:true) }
        }.padding(14).frame(maxWidth:.infinity,minHeight:148,alignment:.leading).surface()
            .contextMenu { if !t.locked { Button("Log entry") { model.trackLog(t) }; Button("Edit tracker") { model.modal = .trackEdit(t) } } }
    }
    private var spoken:String { t.locked ? model.state.tracking.displayName(t) + ", locked" : "View \(t.name) details" }
    private var standing:String {
        if t.locked { return "" }
        return (quick?.favorite == true ? "Favourite, " : "") + progress.inWords + (p.met ? ", Goal met" : "")
    }
    private var progress:String { t.goal == nil ? "\(p.todayCount) today" : t.progressText(p.total) }
}

/// One check-in in Today's strip: tap logs, hold opens the entry.
struct CheckInPill: View {
    @Environment(Planner.self) var model
    let t:Tracker
    private let icons = IconScale()
    init(t:Tracker) { self.t = t }
    var body: some View {
        let book = model.state.tracking
        if let p = book.stats(t.id) {
            HStack(spacing:8) {
                TrackRing(t:t,p:p,size:22*icons.value)
                Text(book.displayName(t)).font(.type(.labelLg))
                if !t.locked { LengthText(t.goal == nil ? "\(p.todayCount) today" : t.progressText(p.total)).font(.bodyText(13)).foregroundStyle(Color.muted) }
            }.lineLimit(1).padding(.horizontal,12).frame(minHeight:48)
                .background { Capsule().fill(Color.sheet).overlay(Capsule().stroke(Color.line,lineWidth:0.7)).padding(.vertical,3) }
                .contentShape(Rectangle())
                .onTapGesture { model.trackLog(t,quick:true) }
                .onLongPressGesture { model.trackLog(t) }
                .accessibilityElement(children:.combine).accessibilityAddTraits(.isButton)
                .accessibilityAction { model.trackLog(t,quick:true) }
                .accessibilityAction(named:"Log entry") { model.trackLog(t) }
        }
    }
}

struct DoseRows: View {
    @Environment(Planner.self) var model
    let t:Tracker
    var body: some View {
        VStack(spacing:0) {
            ForEach(model.state.tracking.stats(t.id)?.doses ?? []) { dose in
                let name = VStack(alignment:.leading) { Text(t.name); Text(dose.time.reminderTime(model.state.settings.timeFormat)).foregroundStyle(Color.muted) }
                // Large text: the choices go under the name instead of breaking inside a word.
                ViewThatFits(in:.horizontal) {
                    HStack { name; Spacer(); choices(dose) }.lineLimit(1)
                    VStack(alignment:.leading,spacing:8) { name; choices(dose) }.frame(maxWidth:.infinity,alignment:.leading)
                }.font(.bodyText(14,bold:true)).padding(12)
            }
        }.surface()
    }
    @ViewBuilder private func choices(_ dose:TrackProgress.Dose) -> some View {
        if let taken = dose.taken { Text(taken ? "Taken" : "Skipped").chip(active:taken) }
        else {
            HStack(spacing:8) {
                Button { ask(dose,true) } label: { Text("Taken").fixedSize().foregroundStyle(.white).padding(.horizontal,16).frame(minHeight:44).background(Color.action,in:Capsule()) }
                Button { ask(dose,false) } label: { Text("Skipped").fixedSize().foregroundStyle(Color.ink).padding(.horizontal,16).frame(minHeight:44).background(Color.tray,in:Capsule()) }
            }.buttonStyle(.plain)
        }
    }
    /// A dose is only saved after a second look, and a second one right after the first says so.
    private func ask(_ dose:TrackProgress.Dose,_ taken:Bool) {
        let what = "Log the \(dose.time.reminderTime(model.state.settings.timeFormat)) dose as \(taken ? "taken" : "skipped")"
        let id = t.fields.first { $0.role == "medicationTaken" }?.id ?? ""
        let again = taken && model.state.tracking.repeated(t,[TrackValue(fieldId:id,value:"true")],at:Int64(model.now.timeIntervalSince1970*1000),occurrence:dose.id) != nil
        model.logQuestion = LogQuestion(title:t.name,message:again ? "You logged a dose a few minutes ago. " + what + " too?" : what + "?",button:"Log dose") { record(dose,taken) }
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
