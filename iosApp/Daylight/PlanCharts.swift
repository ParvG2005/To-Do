import SwiftUI

/// The days of a week or range, how full each is, and its work, which can be dragged to another day.
struct LoadChart: View {
    @Environment(Planner.self) var model
    @Environment(\.dynamicTypeSize) private var textSize
    let report:PlanReport
    let selected:Date
    /// A range also lists the deadlines of each day.
    var lists = false
    var choose:(Date)->Void
    @State private var target:String?
    @State private var pending:PendingMove?
    @State private var places = Places()
    /// Only the actual current date gets the row tint. It used to follow `selected`, which the week arrows
    /// move by 7 days, so the same weekday looked like "today" in every other week.
    static func isToday(_ day:String, now:Date) -> Bool { day == Dates.day(now) }
    var maximum: CGFloat { CGFloat(max(60,report.days.map { max($0.capacity,$0.minutes) }.max() ?? 60)) * 1.15 }
    /// What the meter says: "3h planned against 4h capacity".
    static func spoken(_ day:PlanDay) -> String {
        (day.minutes.durationLabel + " planned" + (day.hasCapacity ? " against \(day.capacity.durationLabel) capacity" : ". Capacity not set")).inWords
    }
    var body: some View {
        VStack(spacing:0) {
            ForEach(report.days) { day in
                row(day)
                if day.id != report.days.last?.id { Divider() }
            }
        }.clipShape(RoundedRectangle(cornerRadius:12)).surface()
        .asksWhichDates($pending,model)
        ViewThatFits(in:.horizontal) {
            HStack { key(0); Spacer(); key(1); Spacer(); key(2); Spacer(); key(3) }
            Grid(alignment:.leading,horizontalSpacing:20,verticalSpacing:6) { GridRow { key(0); key(1) }; GridRow { key(2); key(3) } }
            VStack(alignment:.leading,spacing:6) { ForEach(0..<4,id:\.self) { key($0) } }
        }.font(.bodyText(12)).foregroundStyle(Color.muted)
        LengthText("\(report.taskCount) \(report.taskCount == 1 ? "task" : "tasks") · \(report.commitments) \(report.commitments == 1 ? "commitment" : "commitments") · " +
                   (report.days.contains(where:\.hasCapacity) ? report.capacity.durationLabel + " capacity" : "Capacity not set"))
            .font(.type(.bodySm)).foregroundStyle(Color.muted)
    }
    private func key(_ n:Int) -> some View {
        let (name,icon,tint) = [("Work blocks","square.fill",Color.blueInk),("Capacity","line.diagonal",.muted),("Deadlines","flag",.muted),("Repeats","repeat",.plum)][n]
        return HStack(spacing:5) { Image(systemName:icon).foregroundStyle(tint).accessibilityHidden(true); Text(name) }.lineLimit(1).fixedSize()
    }
    @ViewBuilder private func row(_ day:PlanDay) -> some View {
        let date = day.date.planDate ?? selected
        let today = Self.isToday(day.date,now:model.now)
        VStack(alignment:.leading,spacing:5) {
            Button { choose(date) } label: { summary(day,date,today).frame(minHeight:44).contentShape(Rectangle()) }
                .foregroundStyle(today ? Color.blueInk : Color.ink)
            if day.overBy > 0 {
                Button { model.modal = .over(day.date) } label: {
                    HStack(spacing:5) {
                        Image(systemName:"exclamationmark.triangle").accessibilityHidden(true)
                        LengthText(day.overBy.overText)
                        Image(systemName:"chevron.right").imageScale(.small).accessibilityHidden(true)
                    }.font(.bodyText(13,bold:true)).foregroundStyle(Color.signal)
                        .frame(minHeight:44).contentShape(Rectangle())
                }.accessibilityHint("See choices").frame(maxWidth:.infinity,alignment:.trailing)
            }
            let blocks = day.events.filter { $0.block != nil && !$0.done }
            if !blocks.isEmpty {
                ScrollView(.horizontal,showsIndicators:false) { HStack(spacing:6) { ForEach(blocks) { pill($0,day) } } }
            }
            if lists {
                ForEach(day.events.filter { $0.kind == "deadline" && !$0.locked && !$0.done }) { event in
                    if let task = model.state.item(event.taskId) {
                        Button { model.path.append(.item(task.id)) } label: {
                            VStack(alignment:.leading,spacing:2) {
                                Text(task.title).foregroundStyle(Color.ink).multilineTextAlignment(.leading)
                                Fact(icon:"flag",text:model.dueText(event.start,soon:event.dueSoon == true),
                                     tint:event.start.overdue(at:model.now) ? .signal : event.dueSoon == true ? .ink : .muted)
                            }.frame(maxWidth:.infinity,minHeight:48,alignment:.leading).contentShape(Rectangle())
                        }
                    }
                }
            }
        }.padding(.horizontal,14).padding(.vertical,7)
        .background(target == day.date || today && target == nil ? Color.wash : Color.clear)
        .onGeometryChange(for:CGFloat.self) { $0.frame(in:.global).minY } action: { places.top[day.date] = $0 }
        .onDrop(of:[.text],delegate:DayDrop(day:day.date,target:$target,model:model,places:places) { drop($0,on:day.date) })
    }
    private func drop(_ key:String, on day:String) {
        if key.hasPrefix("unscheduled:") {
            let id = String(key.dropFirst("unscheduled:".count))
            if model.state.item(id) != nil { model.modal = .block(id,WorkBlock(date:day,time:"09:00"),nil) }
        } else if let from = report.days.first(where:{ $0.events.contains { $0.id == key } }), let event = from.events.first(where:{ $0.id == key }),
                  event.block != nil, !event.locked {
            move(event,from:from.date,to:day)
        }
    }
    private func summary(_ day:PlanDay, _ date:Date, _ today:Bool) -> some View {
        let large = textSize.isAccessibilitySize
        let layout = large ? AnyLayout(VStackLayout(alignment:.leading,spacing:8)) : AnyLayout(HStackLayout(spacing:10))
        return layout {
            VStack(alignment:.leading,spacing:3) {
                Text(date.label("EEE d")).font(.bodyText(16,bold:true)).multilineTextAlignment(.leading)
                if today { Text("Today").font(.bodyText(12)) }
                HStack(spacing:8) {
                    if day.deadlines > 0 { count(day.deadlines,"flag","deadline") }
                    if day.repeats > 0 { count(day.repeats,"repeat","repeat").foregroundStyle(Color.plum) }
                }
            }.frame(width:large ? nil : 67,alignment:.leading)
            GeometryReader { geo in
                let unit = geo.size.width / maximum
                ZStack(alignment:.leading) {
                    Capsule().fill(Color.tray).frame(height:7)
                    Capsule().fill(day.overBy > 0 ? Color.signal : day.isClosed ? Color.muted : Color.action).frame(width:unit*CGFloat(day.minutes),height:7)
                    if day.hasCapacity {
                        if !day.isClosed { Capsule().fill(Color.action).frame(width:unit*CGFloat(min(day.capacity,day.minutes)),height:7) }
                        Rectangle().fill(Color.muted).frame(width:1,height:20).offset(x:unit*CGFloat(day.capacity))
                    }
                }.frame(height:9)
            }.frame(height:10).accessibilityElement().accessibilityLabel(Self.spoken(day))
            VStack(alignment:large ? .leading : .trailing,spacing:2) {
                // Beside the meter "Closed" stands over the time; there is no room for both on one line.
                LengthText(large ? day.load : day.load.replacingOccurrences(of:" · ",with:"\n")).accessibilityLabel(day.load.inWords).monospacedDigit().foregroundStyle(day.overBy > 0 ? Color.signal : day.isClosed ? Color.muted : Color.ink)
                    .accessibilityHidden(!day.isClosed)
                if !day.hasCapacity { Text("Capacity not set").font(.bodyText(12)).foregroundStyle(Color.muted).accessibilityHidden(true) }
                if day.recurringMinutes > 0 {
                    HStack(spacing:3) { Image(systemName:"repeat").imageScale(.small); Text(day.recurringMinutes.durationLabel) }
                        .font(.bodyText(12)).foregroundStyle(Color.plum)
                        .accessibilityElement(children:.ignore).accessibilityLabel(day.recurringMinutes.durationLabel.inWords + " repeating")
                }
            }.multilineTextAlignment(large ? .leading : .trailing).frame(width:large ? nil : 78,alignment:.trailing)
        }
    }
    private func count(_ n:Int, _ icon:String, _ name:String) -> some View {
        HStack(spacing:3) { Image(systemName:icon).imageScale(.small); Text("\(n)") }.font(.bodyText(12))
            .accessibilityElement(children:.ignore).accessibilityLabel("\(n) \(name)" + (n == 1 ? "" : "s"))
    }
    /// Tap opens the task. Holding opens its menu, and moving on from there drags it to another day.
    @ViewBuilder private func pill(_ event:PlanEvent, _ day:PlanDay) -> some View {
        if event.locked {
            // Locked Private work: untitled, not movable; tap starts the Private lock.
            Button { Task { await model.unlock() } } label: {
                Label(event.minutes.durationLabel,systemImage:"lock")
                    .font(.bodyText(13,bold:true)).foregroundStyle(Color.muted)
                    .padding(.horizontal,10).padding(.vertical,6).background(Color.tray,in:Capsule()).frame(minHeight:44)
            }.accessibilityLabel("Private task")
        } else {
            let title = model.state.item(event.taskId)?.title ?? "Work", time = event.chipStart(model.state.settings.timeFormat)
            let length = event.block?.time == nil ? nil : event.minutes.durationLabel
            Button { model.path.append(.item(event.taskId)) } label: {
                HStack(spacing:6) {
                    Text(time).font(.bodyText(13)).monospacedDigit().foregroundStyle(Color.muted)
                    if !event.blockedBy.isEmpty { Image(systemName:"link") }
                    Text(title)
                    if let length { Text(length).font(.bodyText(13)).monospacedDigit().foregroundStyle(Color.muted) }
                    if event.overlap { Image(systemName:"square.on.square").foregroundStyle(Color.muted) }
                }.lineLimit(1).font(.bodyText(13,bold:true)).padding(.horizontal,10).padding(.vertical,6).background(Color.paper,in:Capsule())
                    .frame(minHeight:44).contentShape(Rectangle())
            }
            .accessibilityLabel([time,title,length?.inWords,event.blockedBy.isEmpty ? nil : "Blocked",event.overlap ? "Overlap" : nil].compactMap(\.self).joined(separator:", "))
            .accessibilityActions { ForEach(model.moveActions(event),id:\.name) { action in Button(action.name) { action.run() } } }
            .contextMenu { choices(event,day) }
            .onDrag {
                model.carried = Carried(event:event,from:day.date)
                return CarriedItem(event.id) { model.carried = nil; model.over = nil; target = nil }
            }
        }
    }
    @ViewBuilder private func choices(_ event:PlanEvent, _ day:PlanDay) -> some View {
        Button("Open task",systemImage:"arrow.up.forward.square") { model.path.append(.item(event.taskId)) }
        if !event.done, !event.locked { Button("Start focus",systemImage:"timer") { model.focusOn(event) } }
        Button(Planner.moveTitle,systemImage:"clock") { model.modal = .shift(event) }
        if event.overlap, let clash = Clash.all(day).first(where:{ $0.first.id == event.id || $0.second.id == event.id }) {
            Button("See what it overlaps",systemImage:"square.on.square") { model.modal = .overlap(clash,day.date) }
        }
        Menu("Move block to",systemImage:"calendar") {
            ForEach(near(day)) { other in
                Button { move(event,from:day.date,to:other.date) } label: {
                    Text(other.date.planDate?.label("EEE d MMM") ?? other.date)
                    Text(other.load)
                }
            }
        }
    }
    /// The days a week before and after, so the menu of a long range stays short.
    private func near(_ day:PlanDay) -> [PlanDay] {
        guard let at = report.days.firstIndex(where:{ $0.id == day.id }) else { return [] }
        return report.days[max(0,at-7)...min(report.days.count-1,at+7)].filter { $0.id != day.id }
    }
    private func move(_ event:PlanEvent, from:String, to:String) {
        guard let days = Dates.between(from,to), days != 0 else { return }
        pending = model.drop(event,at:model.start(event,days:days))
    }
}
/// A day of the week under a dragged block or unscheduled task. A drop moves it, so it carries no copy badge.
private struct DayDrop: DropDelegate {
    let day:String
    @Binding var target:String?
    let model:Planner
    let places:Places
    let drop:@MainActor (String)->Void
    func dropEntered(info:DropInfo) { place(info); target = day; model.over = day }
    func dropUpdated(info:DropInfo) -> DropProposal? { place(info); return DropProposal(operation:.move) }
    private func place(_ info:DropInfo) {
        let windows = UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.keyWindow }
        if let top = places.top[day], let window = windows.first { model.drag.place(top + info.location.y,in:window.bounds.height) }
    }
    func dropExited(info:DropInfo) {
        if target == day { target = nil }
        if model.over == day { model.over = nil }
    }
    func performDrop(info:DropInfo) -> Bool {
        dropExited(info:info)
        model.carried = nil
        guard let provider = info.itemProviders(for:[.text]).first else { return false }
        let drop = drop
        _ = provider.loadObject(ofClass:String.self) { key,_ in
            if let key { Task { @MainActor in drop(key) } }
        }
        return true
    }
}
/// Where each day is on screen. Not observed, because it changes with every bit of scrolling.
@MainActor private final class Places { var top = [String:CGFloat]() }
/// What a drag holds. The system lets go of it once the drag is over. That is the only sign of a drag that ends
/// without a drop: the day under the finger isn't told. The system may ask for more than one, so the last one counts.
private final class CarriedItem: NSItemProvider, @unchecked Sendable {
    @MainActor private static var held = 0
    private var ended: (@MainActor () -> Void)?
    @MainActor convenience init(_ id:String, ended:@escaping @MainActor () -> Void) {
        self.init(object:id as NSString)
        self.ended = ended
        Self.held += 1
    }
    deinit {
        guard let ended else { return }
        Task { @MainActor in
            Self.held -= 1
            if Self.held == 0 { ended() }
        }
    }
}
/// Work on its way to another day of the week.
struct Carried { let event: PlanEvent, from: String }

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
    /// On Today it folds.
    var today = false
    var body: some View {
        if !ids.isEmpty {
            VStack(alignment:.leading,spacing:4) {
                let title = "Unscheduled · \(ids.count)"
                Group { if today { FoldHeading(section:"unscheduled",title:title) } else { Text(title).sectionLabel() } }.padding(.horizontal,12)
                // Thousands of tasks can be without a day, so only the rows near the screen are drawn.
                if !(today && model.folded("unscheduled") == true) {
                    LazyVStack(alignment:.leading,spacing:4) {
                        ForEach(ids,id:\.self) { id in
                            if let item = model.state.item(id) {
                                HStack {
                                    TaskLine(item:item,wash:false)
                                    Button { model.modal = .schedule([id]) } label: { Image(systemName:"calendar.badge.plus").frame(width:44,height:44) }
                                        .accessibilityLabel("Schedule \(item.title)")
                                }.background(model.selecting && model.selected.contains(id) ? Color.wash : Color.clear).draggable("unscheduled:" + id)
                            }
                        }
                    }
                }
            }.padding(.vertical,14).padding(.horizontal,4).background(Color.tray,in:RoundedRectangle(cornerRadius:14))
        }
    }
}
