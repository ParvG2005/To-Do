import SwiftUI

struct DayContent: View {
    @Environment(Planner.self) var model
    @Environment(\.horizontalSizeClass) private var sizeClass
    let day:PlanDay
    var today = false
    var overdue = [PlanEvent]()
    /// One section of Today, or all of them.
    var only:String?
    private func shows(_ section:String) -> Bool { only == nil || only == section }
    private func open(_ section:String) -> Bool { !today || model.folded(section) != true }
    var body: some View {
        // Date-only items sit in the all-day strip; timed deadlines are pins on the timeline (DESIGN Deadline pin).
        // Locked Private items have no title, so they appear only as timeline segments and the "N private tasks" row.
        let strip = Self.allDay(day)
        // While locked, only Private work blocks are drawn (untitled); locked deadlines count only in Month density (DESIGN).
        let timed = Self.timed(day,today:today,now:model.now)
        let wide = today && sizeClass == .regular
        let checkIns = today ? model.state.tracking.checkIns : []
        if wide {
            ForEach(Self.groups(overdue:overdue,allDay:strip).filter { shows($0.section) },id:\.title) { group in
                VStack(alignment:.leading,spacing:10) {
                    FoldHeading(section:group.section,title:"\(group.title) · \(group.events.count)")
                    if open(group.section) {
                        VStack(spacing:0) {
                            ForEach(group.events) { event in
                                EventRow(event:event,wide:true)
                                if event.id != group.events.last?.id { Divider() }
                            }
                        }.surface()
                    }
                }
            }
        } else if !today && !strip.isEmpty {
            // "All day", not "due": the strip also holds all-day work, and timed deadlines are pins on the timeline.
            // The header's "N due" is the shared plan's own count, so the two no longer claim the same thing.
            Text("All day · \(strip.count)").sectionLabel()
            VStack(spacing:0) {
                ForEach(strip) { event in EventRow(event:event) }
            }.surface()
        }
        if today && shows("allDay") {
            TodayStrip(allDay:wide ? [] : strip,checkIns:checkIns)
            // Each dose keeps its own Taken and Skipped, apart from the one-tap check-ins.
            if open("allDay") { ForEach(checkIns.filter { !$0.locked && $0.starterKind == "medication" && model.state.tracking.stats($0.id)?.doses.isEmpty == false }) { DoseRows(t:$0) } }
        }
        if shows("timeline") { schedule(timed,wide:wide) }
    }
    @ViewBuilder private func schedule(_ timed:[PlanEvent],wide:Bool) -> some View {
        if day.privateCount > 0 {
            Button { Task { await model.unlock() } } label: {
                Label(day.privateCount == 1 ? "1 private task" : "\(day.privateCount) private tasks",systemImage:"lock")
                    .frame(maxWidth:.infinity,alignment:.leading).padding().surface()
            }.foregroundStyle(Color.muted)
        }
        DayWarnings(day:day)
        if Self.showsTimeline(day,today:today,behind:!overdue.isEmpty) {
            // Only once it was folded, so that a day that never was looks as it did.
            if today, model.folded("timeline") != nil { FoldHeading(section:"timeline",title:"Timeline") }
            else if wide { Text("Schedule").sectionLabel() }
            if open("timeline") { Timeline(day:day,events:timed) }
        }
    }
}

extension DayContent {
    /// The groups above the schedule when Today has room for full rows. An empty one is left out.
    static func groups(overdue:[PlanEvent], allDay:[PlanEvent]) -> [(section:String, title:String, events:[PlanEvent])] {
        [("overdue","Overdue",overdue.filter { !$0.locked }),("allDay","All day",allDay)].filter { !$0.2.isEmpty }
    }
    /// The "All day" strip: date-only deadlines, all-day blocks and all-day repeating occurrences.
    static func allDay(_ day:PlanDay) -> [PlanEvent] { day.events.filter { $0.start.time == nil && !$0.locked } }
    /// Today has no empty timeline: until something is planned or behind, its card or the tray says what to do.
    static func showsTimeline(_ day:PlanDay, today:Bool, behind:Bool) -> Bool { !today || behind || !day.events.isEmpty }
    /// What the timeline draws. On Today, deadlines that have passed are in Overdue instead.
    static func timed(_ day:PlanDay, today:Bool, now:Date) -> [PlanEvent] {
        day.events.filter { $0.start.time != nil && !($0.locked && $0.kind == "deadline") }
            .filter { !(today && !$0.done && $0.kind == "deadline" && $0.start.overdue(at:now)) }
    }
}

/// Today's all-day items and check-ins in one strip that scrolls sideways.
struct TodayStrip: View {
    @Environment(Planner.self) private var model
    let allDay: [PlanEvent]
    let checkIns: [Tracker]
    /// The count says that more may wait past the edge of the strip.
    static func title(allDay:Int, checkIns:Int) -> String {
        (checkIns == 0 ? "All day" : allDay == 0 ? "Check-ins" : "All day and check-ins") + " · \(allDay + checkIns)"
    }
    var body: some View {
        if !allDay.isEmpty || !checkIns.isEmpty {
            VStack(alignment:.leading,spacing:6) {
                FoldHeading(section:"allDay",title:Self.title(allDay:allDay.count,checkIns:checkIns.count))
                if model.folded("allDay") != true { ScrollView(.horizontal) {
                    HStack(spacing:8) {
                        ForEach(allDay) { EventRow(event:$0,pill:true) }
                        ForEach(checkIns) { CheckInPill(t:$0) }
                    }.padding(.horizontal,1)
                }.scrollIndicators(.hidden) }
            }
        }
    }
}

/// A locked Private task (DESIGN Locked private tasks row): untitled, never opens task detail;
/// tapping starts the Private lock, like the "N private tasks" row.
struct LockedEventRow: View {
    @Environment(Planner.self) var model
    var event: PlanEvent
    var compact = false
    var body: some View {
        Button { Task { await model.unlock() } } label: {
            HStack(spacing:6) {
                Image(systemName:event.kind == "deadline" ? "flag" : "lock").frame(width:compact ? 28 : 40)
                if !compact || event.kind == "deadline" { Text("Private").font(.type(compact ? .labelLg : .bodyLg)) }
                if event.start.time != nil {
                    Text(timeRange).font(.bodyText(12)).monospacedDigit().lineLimit(1)
                }
                Spacer(minLength:0)
            }.foregroundStyle(Color.muted).frame(maxWidth:.infinity,minHeight:compact ? 0 : 44,alignment:.leading).contentShape(Rectangle())
        }
        .accessibilityElement(children:.ignore)
        .accessibilityLabel("Private task")
        .accessibilityHint("Unlocks Private")
        .accessibilityAddTraits(.isButton)
    }
    var timeRange: String { event.timeRange(model.state.settings.timeFormat) }
}

struct EventRow: View {
    @Environment(Planner.self) var model
    var event: PlanEvent
    var compact = false
    var wide = false
    /// Side-by-side timeline column: the options menu moves to the context menu.
    var narrow = false
    /// An all-day item in Today's strip.
    var pill = false
    /// Room for a line about the deadline under the time.
    var tall = false
    /// Set on the timeline, where holding a block picks it up: letting go without moving opens the menu.
    var menu: Binding<Bool>?
    @Environment(\.dynamicTypeSize) private var textSize
    @State private var deleting = false
    @State private var offset:CGFloat = 0
    var body: some View {
        if event.locked {
            LockedEventRow(event:event,compact:compact)
        } else if let task = model.state.item(event.taskId), pill {
            HStack(spacing:0) {
                tick(task)
                Button { open(task) } label: {
                    HStack(spacing:6) {
                        if event.kind == "deadline" { Image(systemName:"flag").accessibilityLabel("Due") }
                        if event.occurrenceId != nil { Image(systemName:"repeat").foregroundStyle(Color.plum).accessibilityLabel("Repeats") }
                        Text(task.title).foregroundStyle(event.done ? Color.muted : Color.ink).strikethrough(event.done)
                        if !event.blockedBy.isEmpty { Label("\(event.blockedBy.count)",systemImage:"link").accessibilityLabel("Blocked by \(event.blockedBy.count)") }
                        if event.missed > 0 { Text("\(event.missed) missed").foregroundStyle(Color.signal) }
                    }.font(.type(.labelLg)).foregroundStyle(Color.muted).lineLimit(1)
                        .padding(.trailing,options ? 0 : 14).frame(minHeight:48).contentShape(Rectangle())
                }.accessibilityActions { moves }
                if options { optionsButton(task) }
            }.background { Capsule().fill(Color.tray).padding(.vertical,3) }
            .modifier(RowMenu(title:task.title,open:menu) { actions })
            .confirmationDialog("Delete repeating task",isPresented:$deleting,titleVisibility:.visible) { deletions(task) }
        } else if let task = model.state.item(event.taskId) {
            HStack(spacing:0) {
                tick(task)
                Button { open(task) } label: {
                    if wide {
                        HStack {
                            Text(task.title).font(.bodyText(17)).foregroundStyle(event.done ? Color.muted : Color.ink).strikethrough(event.done)
                                .multilineTextAlignment(.leading)
                            if !event.blockedBy.isEmpty { Image(systemName:"link").foregroundStyle(Color.muted) }
                            Spacer()
                            if !event.done && event.start.overdue(at:model.now) {
                                Text("Overdue · " + event.start.localDate.label("EEE")).font(.bodyText(13,bold:true)).foregroundStyle(Color.signal)
                                    .padding(.horizontal,10).padding(.vertical,5).background(Color.signal.opacity(0.09),in:Capsule())
                            } else if event.start.time != nil {
                                Text(moment).font(.bodyText(14)).foregroundStyle(soon ? Color.ink : Color.muted)
                            } else if let folder = model.state.folder(task.listId) {
                                Text(folder.name).chip()
                            } else { Text("All day").font(.bodyText(14)).foregroundStyle(Color.muted) }
                        }.padding(.trailing,8).frame(maxWidth:.infinity,minHeight:44,alignment:.leading).contentShape(Rectangle())
                    } else if narrow {
                        // Side-by-side column: the title gets two lines and the time shortens to its start
                        // (the card's position already shows the range), then drops if the card is too short.
                        // VoiceOver still hears the whole title, range and overlap.
                        ViewThatFits(in:.vertical) {
                            if let note, tall {
                                VStack(alignment:.leading,spacing:2) {
                                    narrowTitle(task); narrowMeta(event.overlap)
                                    Fact(icon:"flag",text:note.text,tint:note.strong ? .ink : .muted)
                                }
                            }
                            if event.overlap {
                                VStack(alignment:.leading,spacing:2) { narrowTitle(task); narrowMeta(false); overlapMark.font(.bodyText(12)).foregroundStyle(Color.muted).lineLimit(1).minimumScaleFactor(0.75) }
                            }
                            VStack(alignment:.leading,spacing:2) { narrowTitle(task); narrowMeta(event.overlap) }
                            narrowTitle(task)
                        }
                        .frame(maxWidth:.infinity,minHeight:44,alignment:.leading).contentShape(Rectangle())
                        .accessibilityElement(children:.ignore)
                        .accessibilityLabel(([task.title,timeRange,note?.text] + [event.overlap ? "overlaps another item" : nil]).compactMap(\.self).joined(separator:", "))
                    } else {
                        VStack(alignment:.leading,spacing:2) {
                            Text(task.title).font(.bodyText(compact ? 14 : 16,bold:compact)).foregroundStyle(Color.ink).strikethrough(event.done).lineLimit(compact ? 1 : 3)
                                .multilineTextAlignment(.leading)
                            Group {
                                if compact {
                                    let time = HStack(spacing:4) { signs; Text(timeRange).monospacedDigit() }.lineLimit(1)
                                    if let note {
                                        let due = Fact(icon:"flag",text:note.text,tint:note.strong ? .ink : .muted)
                                        // A short card has one line under its title. The time stays, and the deadline joins it when both fit.
                                        if tall { time; due }
                                        else { ViewThatFits(in:.horizontal) { HStack(spacing:8) { time; due.lineLimit(1) }; time.accessibilityHint(note.text) } }
                                    } else { time }
                                }
                                else {
                                    // Large text: the length and the overlap move to a line of their own.
                                    ViewThatFits(in:.horizontal) {
                                        HStack(spacing:4) { signs; Text(moment).foregroundStyle(soon ? Color.ink : Color.muted); if let length { LengthText("· " + length) }; if event.overlap { overlapMark } }.lineLimit(1)
                                        VStack(alignment:.leading,spacing:2) {
                                            HStack(spacing:4) { signs; Text(moment).foregroundStyle(soon ? Color.ink : Color.muted).multilineTextAlignment(.leading) }
                                            HStack(spacing:8) { if let length { LengthText(length) }; if event.overlap { overlapMark } }
                                        }
                                    }
                                    if let note { Fact(icon:"flag",text:note.text,tint:note.strong ? .ink : .muted) }
                                }
                            }.font(.bodyText(12)).foregroundStyle(Color.muted)
                        }.frame(maxWidth:.infinity,minHeight:44,alignment:.leading).contentShape(Rectangle())
                    }
                }.buttonStyle(CardPress(held:menu != nil && model.drag.event != nil))
                    .accessibilityActions { moves; if narrow { actions } }
                if options && !narrow { optionsButton(task) }
            }.padding(.vertical,compact || model.compact ? 0 : 5).padding(.trailing,6)
            .modifier(RowMenu(title:task.title,open:menu) { actions })
            .offset(x:offset)
            .background(alignment:.trailing) { if offset < -24 { Button("Skip") { skip() }.padding(.horizontal,8) } }
            .simultaneousGesture(DragGesture(minimumDistance:25).onEnded { value in
                if event.occurrenceId != nil && !model.drag.holding && abs(value.translation.width) > abs(value.translation.height) {
                    withAnimation { offset = value.translation.width < -25 ? -60 : 0 }
                }
            })
            .confirmationDialog("Delete repeating task",isPresented:$deleting,titleVisibility:.visible) { deletions(task) }
        }
    }
    private var options: Bool { event.occurrenceId != nil || event.block != nil || event.kind == "deadline" && !event.done }
    private func open(_ task:Item) { if !model.drag.holding { model.path.append(.item(task.id)) } }
    private func tick(_ task:Item) -> some View {
        Button { if !model.drag.holding { model.toggle([task.id],complete:!event.done,occurrence:event.occurrenceId) } } label: {
            Image(systemName:event.done ? "checkmark.circle.fill" : "circle").iconFont(20,weight:.light)
                .foregroundStyle(event.done ? Color.moss : Color.muted).frame(width:narrow ? (textSize.isAccessibilitySize ? 38 : 30) : 40,height:44)
        }.accessibilityLabel((event.done ? "Reopen " : "Complete ") + task.title)
    }
    private func optionsButton(_ task:Item) -> some View {
        Menu { actions } label: { Image(systemName:"ellipsis").frame(width:38,height:44) }.accessibilityLabel("Options for \(task.title)")
    }
    @ViewBuilder private func deletions(_ task:Item) -> some View {
        Button("This one",role:.destructive) { model.changeOccurrence(event,status:"canceled") }
        Button("This and future",role:.destructive) {
            if let key = event.occurrenceId { model.endSeries(task.id,from:key) }
        }
        Button("All",role:.destructive) { model.send("deleteTasks",["ids":[task.id]],toast:"Task deleted") }
    }
    @ViewBuilder private var signs: some View {
        if event.kind == "deadline" { Image(systemName:"flag") }
        if event.occurrenceId != nil { Image(systemName:"repeat").foregroundStyle(Color.plum) }
        if event.missed > 0 { Text("\(event.missed) missed").foregroundStyle(Color.signal) }
        if !event.blockedBy.isEmpty { Label("\(event.blockedBy.count)",systemImage:"link") }
    }
    /// A timed block: its day and the whole range, so a block that crosses midnight reads the same on both
    /// days ("Tue 15 Dec 22:30–01:30"). Anything else: when it is due.
    private var moment: String {
        let format = model.state.settings.timeFormat
        if event.kind == "deadline" { return model.dueText(event.start,soon:soon) }
        guard let end = event.blockEnd else { return event.start.label(model.now,format) }
        return (event.continues() ? "↳ " : "") + event.start.label(model.now,format) + "–" + Dates.clock(end,format)
    }
    private var soon: Bool { event.kind == "deadline" && event.dueSoon == true && !event.done }
    /// The deadline of planned work: a quiet flag while the work still fits, or that it ends too late.
    /// A deadline on this same day has its own flag on the page.
    private var note: (text:String,strong:Bool)? {
        guard event.kind == "block", !event.done, let due = model.deadline(of:event) else { return nil }
        if event.endsLate == true { return (model.endsLateText(due),true) }
        guard Dates.day(due.localDate) != Dates.day(event.start.localDate) else { return nil }
        let near = model.deadline(event.taskId,occurrence:event.occurrenceId)?.dueSoon == true
        return (model.dueText(due,soon:near),near)
    }
    @ViewBuilder private var moves: some View {
        ForEach(model.moveActions(event),id:\.name) { action in Button(action.name) { action.run() } }
    }
    /// The whole length of a timed block, not only this day's part.
    private var length: String? {
        let minutes = event.blockEnd != nil ? event.block?.durationMin ?? 0 : event.minutes
        return minutes > 0 ? minutes.durationLabel : nil
    }
    private var overlapMark: some View {
        HStack(spacing:3) { Image(systemName:"square.on.square").accessibilityHidden(true); Text("Overlap") }
    }
    func narrowTitle(_ task:Item) -> some View {
        // A long single word ("Computing") shrinks a little before it truncates.
        Text(task.title).font(.bodyText(13,bold:true)).foregroundStyle(Color.ink).strikethrough(event.done)
            .lineLimit(2).minimumScaleFactor(0.92).multilineTextAlignment(.leading).fixedSize(horizontal:false,vertical:true)
    }
    /// Kind icons, then the range, else the start time; the overlap icon goes first when room runs out.
    func narrowMeta(_ marked:Bool) -> some View {
        let format = model.state.settings.timeFormat
        let icons = HStack(spacing:4) {
            if event.kind == "deadline" { Image(systemName:"flag") }
            if event.occurrenceId != nil { Image(systemName:"repeat").foregroundStyle(Color.plum) }
        }
        let overlap = Image(systemName:"square.on.square")
        return ViewThatFits(in:.horizontal) {
            HStack(spacing:4) { icons; Text(timeRange).monospacedDigit(); if marked { overlap } }
            HStack(spacing:4) { icons; Text(event.startTime(format)).monospacedDigit(); if marked { overlap } }
            HStack(spacing:4) { icons; Text(event.startTime(format)).monospacedDigit() }
            Text(event.startTime(format)).monospacedDigit()
        }.frame(maxWidth:.infinity,alignment:.leading).font(.bodyText(12)).lineLimit(1).foregroundStyle(Color.muted)
    }
    func skip() { offset = 0; model.changeOccurrence(event,status:"skipped") }
    /// "10 AM–11 AM" for blocks (the whole block, also on the day it continues into); the due time for
    /// deadlines (DESIGN Block card: title + time range).
    var timeRange: String { event.timeRange(model.state.settings.timeFormat) }
    @ViewBuilder var actions: some View {
        if !event.done, !event.locked { Button("Start focus") { model.focusOn(event) } }
        if let block = event.block {
            if event.done { Button("Change work time") { model.modal = .block(event.taskId,block,event.occurrenceId) } }
            else { Button(Planner.moveTitle) { model.modal = .shift(event) } }
        }
        if !event.done, event.kind == "deadline" || event.occurrenceId != nil {
            Button("Change deadline") { model.modal = .deadline([event.taskId],occurrence:event.occurrenceId) }
        }
        if event.occurrenceId != nil {
            if !event.done {
                Button("Skip this occurrence") { skip() }
                Button("Postpone") { model.modal = .postpone(event) }
            }
            Button("Delete",role:.destructive) { deleting = true }
        }
    }
}
/// Dims a card under the finger as usual, but not while it is being moved and has to be read.
private struct CardPress: ButtonStyle {
    let held: Bool
    func makeBody(configuration: Configuration) -> some View { configuration.label.opacity(configuration.isPressed && !held ? 0.4 : 1) }
}
/// The menu of a row. Where holding a block moves it, the same choices open once it is let go without moving.
private struct RowMenu<Choices: View>: ViewModifier {
    let title: String
    let open: Binding<Bool>?
    @ViewBuilder let choices: () -> Choices
    func body(content: Content) -> some View {
        if let open { content.confirmationDialog(title,isPresented:open,titleVisibility:.visible) { choices() } }
        else { content.contextMenu { choices() } }
    }
}

struct Timeline: View {
    @Environment(Planner.self) var model
    let day:PlanDay
    let events:[PlanEvent]
    @ScaledMetric private var scale:CGFloat = 63
    @ScaledMetric(relativeTo:.footnote) private var minCard:CGFloat = 46
    /// Hour labels (49) + Daylight Rail; cards start after it.
    private let gutter:CGFloat = 67
    private let railX:CGFloat = 52
    /// The block whose menu opened after it was held without moving.
    @State private var menu:String?
    @State private var pending:PendingMove?
    /// Minute of this day where the event's card starts: a block's own segment for this day when the
    /// shared plan gives one (a block from the previous evening starts at 00:00 here).
    static func startMinute(_ event:PlanEvent, on day:String) -> Int {
        let date = event.segmentStart.map { Date(timeIntervalSince1970:Double($0)/1000) } ?? event.start.localDate
        guard Dates.day(date) == day else { return 0 }
        return Calendar.current.component(.hour,from:date)*60 + Calendar.current.component(.minute,from:date)
    }
    func startMinute(_ event:PlanEvent) -> Int { Self.startMinute(event,on:day.date) }
    /// First and last hour drawn: 8 AM to 6 PM, wider when the day needs it.
    /// With sleeping hours it covers the hours up instead, and the hour it is now on a late or an early day.
    static func hours(_ events:[PlanEvent], on day:String, now:Date, awake:(start:Int,end:Int)? = nil) -> (start:Int, end:Int) {
        var (up,bed) = awake ?? (8,18)
        if awake != nil, day == Dates.day(now) {
            let hour = Calendar.current.component(.hour,from:now)
            up = min(up,hour); bed = max(bed,hour+1)
        }
        return (min(up,events.map { startMinute($0,on:day)/60 }.min() ?? up),
                min(24,max(bed,events.map { (startMinute($0,on:day)+max(45,$0.minutes)+59)/60 }.max() ?? bed)))
    }
    /// Minute of the day where the current-time line goes; nil when this timeline doesn't draw one.
    static func nowLine(_ events:[PlanEvent], on day:String, now:Date, awake:(start:Int,end:Int)? = nil) -> Int? {
        let (start,end) = hours(events,on:day,now:now,awake:awake)
        let clock = Calendar.current.dateComponents([.hour,.minute],from:now)
        let minute = (clock.hour ?? 0)*60 + (clock.minute ?? 0)
        return day == Dates.day(now) && minute >= start*60 && minute < end*60 ? minute : nil
    }
    /// Whether the current time stands where the label of this hour is, which then makes room for it.
    static func covers(_ now:Int?, hour:Int, scale:CGFloat) -> Bool { now.map { abs(CGFloat($0-hour*60))*scale/60 < 14 } ?? false }
    /// Scroll target of "Jump to now".
    static let nowAnchor = "Timeline.now"
    var body: some View {
        let (start,end) = Self.hours(events,on:day.date,now:model.now,awake:model.prefs.awake)
        let items = layout(start:start)
        let railHeight = CGFloat(end-start)*scale
        let now = Self.nowLine(events,on:day.date,now:model.now,awake:model.prefs.awake)
        let drag = model.drag
        let held = drag.day == day.date ? items.first { $0.id == drag.event?.id } : nil
        ZStack(alignment:.topLeading) {
            DaylightRail(start:start,end:end).frame(width:6,height:railHeight).offset(x:railX)
            ForEach(start...end,id:\.self) { hour in
                HStack(spacing:14) {
                    Text(hourLabel(hour)).font(.bodyText(11,bold:true)).foregroundStyle(Color.muted).monospacedDigit().lineLimit(1).minimumScaleFactor(0.4).frame(width:49,alignment:.leading)
                        .opacity(Self.covers(now,hour:hour,scale:scale) ? 0 : 1)
                    Rectangle().fill(Color.line).frame(height:0.6)
                }.offset(y:CGFloat(hour-start)*scale-6)
            }
            // An empty hour takes a new task there.
            ForEach(start..<end,id:\.self) { hour in
                let busy = events.contains { startMinute($0) < hour*60+60 && startMinute($0)+max(1,$0.minutes) > hour*60 }
                Button { model.capture(on:day.date,at:String(format:"%02d:00",hour)) } label: { Color.clear.contentShape(Rectangle()) }
                    .frame(maxWidth:.infinity).frame(height:scale).padding(.leading,gutter)
                    .offset(y:CGFloat(hour-start)*scale)
                    .accessibilityLabel("Add at " + hourLabel(hour)).accessibilityHidden(busy)
            }
            // Deadline pins: a small ink flag on the rail at the due minute.
            ForEach(items.filter(\.pin)) { item in
                Image(systemName:"flag.fill").font(.system(size:11,weight:.semibold))
                    .foregroundStyle(item.event.locked ? Color.muted : Color.ink)
                    .frame(width:16,height:16).background(Color.paper,in:Circle())
                    .offset(x:railX-5,y:item.minuteY-8).accessibilityHidden(true)
            }
            GeometryReader { geo in
                let width = max(120,geo.size.width-gutter)
                HoldArea(day:day.date,hour:scale,cards:items.filter { $0.event.movable }.map { item in
                    var frame = place(item,width)
                    if item.columns == 1 { frame.size.width -= 44 }
                    return HoldArea.Card(event:item.event,frame:frame,clock:startMinute(item.event))
                },drag:drag,drop:drop) { menu = $0.id }
                if let held {
                    // Where the block was, until it is let go.
                    let frame = place(held,width)
                    RoundedRectangle(cornerRadius:10).strokeBorder(Color.muted,style:StrokeStyle(lineWidth:1.5,dash:[5,4]))
                        .frame(width:frame.width,height:frame.height).offset(x:frame.minX,y:frame.minY).accessibilityHidden(true)
                }
                ForEach(items) { item in
                    let frame = place(item,width), lifted = item.id == held?.id
                    let grown = lifted && drag.resizing ? max(minCard,min(item.height+drag.shift,railHeight*2)) : item.height
                    card(lifted ? moved(item) : item,narrow:item.columns > 1)
                        .shadow(color:.black.opacity(lifted ? 0.16 : 0),radius:10,y:4)
                        .frame(width:frame.width,height:grown,alignment:.top)
                        .offset(x:frame.minX,y:frame.minY + (lifted && !drag.resizing ? drag.shift : 0))
                        .zIndex(lifted ? 1 : 0)
                }
                if let held {
                    let minute = startMinute(held.event) + (drag.resizing ? drag.length : drag.minutes)
                    Text(Dates.clock(model.now.at(minute:minute),model.state.settings.timeFormat)).font(.bodyText(11,bold:true)).monospacedDigit()
                        .lineLimit(1).fixedSize().foregroundStyle(Color.toastText).padding(.horizontal,6).padding(.vertical,3)
                        .background(Color.toast,in:RoundedRectangle(cornerRadius:6))
                        .frame(width:gutter-3,alignment:.trailing).offset(y:CGFloat(minute-start*60)*scale/60-10).zIndex(2).accessibilityHidden(true)
                }
            }
            if let minute = now {
                let y = CGFloat(minute-start*60)*scale/60
                // Scrolling goes to where a view is laid out, padding included, so room above it and not padding or an offset.
                VStack(spacing:0) { Color.clear.frame(width:1,height:y); Color.clear.frame(width:1,height:1).id(Self.nowAnchor) }
                    .allowsHitTesting(false).accessibilityHidden(true)
                Text(Dates.clock(model.now,model.state.settings.timeFormat)).font(.bodyText(10,bold:true)).monospacedDigit()
                    .lineLimit(1).minimumScaleFactor(0.6).foregroundStyle(Color.blueInk).padding(.trailing,3).background(Color.paper)
                    .frame(width:49,alignment:.leading).offset(y:y-7).allowsHitTesting(false).accessibilityHidden(true)
                Capsule().fill(Color.blueInk).frame(width:16,height:3).offset(x:railX-5,y:y-1.5)
                    .allowsHitTesting(false).accessibilityHidden(true)
            }
        }.frame(height:max(railHeight+18,(items.map { $0.top+$0.height }.max() ?? 0)+8),alignment:.top).padding(.top,8)
            .asksWhichDates($pending,model)
    }
    private func place(_ item:Item, _ width:CGFloat) -> CGRect {
        let column = width/CGFloat(item.columns)
        return CGRect(x:gutter+CGFloat(item.column)*column,y:item.top,width:column-(item.columns > 1 ? 4 : 0),height:item.height)
    }
    /// The held card with the time it would take. Notes about its old place step back.
    private func moved(_ item:Item) -> Item {
        var event = item.event.shifted(by:model.drag.minutes,length:model.drag.length)
        event.segmentStart = item.event.segmentStart
        return Item(event:event,top:item.top,height:item.height,minuteY:item.minuteY,column:item.column,columns:item.columns,id:item.id)
    }
    private func drop(_ event:PlanEvent, _ minutes:Int?, _ length:Int?) {
        let at = event.start.localDate
        pending = model.drop(event,at:minutes.map { at.at(minute:at.minuteOfDay+$0) },minutes:length)
    }
    @ViewBuilder func card(_ item:Item, narrow:Bool) -> some View {
        if item.pin {
            // Deadline pin label: sits on paper so hour hairlines never cross its text.
            EventRow(event:item.event,compact:true,narrow:narrow).padding(.trailing,4)
                .frame(maxHeight:.infinity).background(Color.paper,in:RoundedRectangle(cornerRadius:10))
        } else if item.event.locked {
            // Untitled neutral segment for locked Private work (DESIGN Locked private tasks row).
            LockedEventRow(event:item.event,compact:true).padding(.leading,6).padding(.top,4)
                .frame(maxWidth:.infinity,maxHeight:.infinity,alignment:.topLeading)
                .background(Color.tray).overlay(alignment:.leading) { Rectangle().fill(Color.muted.opacity(0.5)).frame(width:3) }
                .clipShape(RoundedRectangle(cornerRadius:10))
                .overlay(RoundedRectangle(cornerRadius:10).stroke(Color.line,lineWidth:0.7).allowsHitTesting(false))
        } else {
            // Block card: ultramarine left edge, hairline border, no shadow (only floating sheets get one).
            let id = item.id
            VStack(alignment:.leading,spacing:0) {
                EventRow(event:item.event,compact:true,narrow:narrow,tall:item.height > minCard*1.25,
                         menu:item.event.movable ? Binding(get:{ menu == id },set:{ menu = $0 ? id : nil }) : nil)
                if item.event.overlap && !narrow && item.height > minCard*1.7 {
                    Label("Overlap",systemImage:"square.on.square").font(.type(.labelSm)).foregroundStyle(Color.muted)
                        .padding(.leading,40).padding(.bottom,4)
                }
            }
            .frame(maxWidth:.infinity,maxHeight:.infinity,alignment:.topLeading)
            .background(Color.sheet).overlay(alignment:.leading) { Rectangle().fill(item.event.done ? Color.moss : Color.action).frame(width:3) }
            .clipShape(RoundedRectangle(cornerRadius:10))
            .overlay(RoundedRectangle(cornerRadius:10).stroke(Color.line,lineWidth:0.7).allowsHitTesting(false))
        }
    }
    struct Item:Identifiable {
        let event:PlanEvent
        let top, height, minuteY:CGFloat
        var column = 0, columns = 1
        var id:String
        var pin: Bool { event.kind == "deadline" }
        init(event:PlanEvent, top:CGFloat, height:CGFloat, minuteY:CGFloat, column:Int = 0, columns:Int = 1, id:String? = nil) {
            self.event = event; self.top = top; self.height = height; self.minuteY = minuteY
            self.column = column; self.columns = columns; self.id = id ?? event.id
        }
    }
    /// Places cards at their times. Cards whose drawn extents collide (real overlaps, or short
    /// blocks stretched to the minimum tap height) sit side by side in equal columns.
    func layout(start:Int) -> [Item] {
        var items = events.sorted { startMinute($0) < startMinute($1) }.map { e -> Item in
            let y = CGFloat(startMinute(e)-start*60)*scale/60
            if e.kind == "deadline" { return Item(event:e,top:max(-8,y-minCard/2),height:minCard,minuteY:y) }
            return Item(event:e,top:y,height:max(minCard,CGFloat(e.minutes)*scale/60),minuteY:y)
        }
        var cluster:[Int] = [], bottoms:[CGFloat] = [], clusterEnd:CGFloat = -.infinity
        func close() { for i in cluster { items[i].columns = bottoms.count }; cluster = []; bottoms = [] }
        for i in items.indices {
            let item = items[i]
            if item.top >= clusterEnd - 0.5 { close() }
            if let free = bottoms.firstIndex(where:{ $0 <= item.top + 0.5 }) {
                items[i].column = free; bottoms[free] = item.top+item.height
            } else {
                items[i].column = bottoms.count; bottoms.append(item.top+item.height)
            }
            cluster.append(i)
            clusterEnd = max(clusterEnd,item.top+item.height)
        }
        close()
        return items
    }
    func hourLabel(_ hour:Int) -> String {
        if model.state.settings.timeFormat == "24" { return String(format:"%02d:00",hour%24) }
        return "\(hour%12 == 0 ? 12 : hour%12) \(hour%24 < 12 ? "AM":"PM")"
    }
}

extension PlanEvent {
    /// Start time only, for narrow side-by-side timeline cards ("11 AM", or "↳ 10:30 PM" for a block
    /// continuing from the day before).
    func startTime(_ format:String, calendar:Calendar = .current) -> String {
        let clock = Dates.clock(start.localDate,format)
        return kind != "deadline" && blockEnd != nil && continues(calendar:calendar) ? "↳ " + clock : clock
    }
}

/// DESIGN signature: a slim band that tints from dawn-blue through midday white to dusk-lilac
/// (night stops in Dark). The only gradient in the app.
struct DaylightRail: View {
    let start:Int, end:Int
    var body: some View {
        let span = CGFloat(max(1,end-start))
        let at = { (hour:CGFloat) in min(1,max(0,(hour-CGFloat(start))/span)) }
        Capsule().fill(LinearGradient(stops:[
            .init(color:.railDawn,location:at(7)),
            .init(color:.railDay,location:at(11)),
            .init(color:.railDay,location:at(15)),
            .init(color:.railDusk,location:at(19))
        ],startPoint:.top,endPoint:.bottom))
        .overlay(Capsule().stroke(Color.line,lineWidth:0.5))
        .accessibilityHidden(true)
    }
}
