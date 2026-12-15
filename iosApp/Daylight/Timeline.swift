import SwiftUI

struct DayContent: View {
    @Environment(Planner.self) var model
    @Environment(\.horizontalSizeClass) private var sizeClass
    let day:PlanDay
    var today = false
    var overdue = [PlanEvent]()
    var body: some View {
        let strip = day.events.filter { $0.start.time == nil || $0.kind == "deadline" }
            .filter { !(today && !$0.done && $0.kind == "deadline" && $0.start.overdue(at:model.now)) }
        let timed = day.events.filter { $0.start.time != nil && $0.kind != "deadline" }
        let wide = today && sizeClass == .regular
        let rows = wide ? overdue + strip : strip
        if wide && !rows.isEmpty {
            VStack(spacing:10) {
                HStack { Text("Due today"); Spacer(); Text("\(rows.count)") }.sectionLabel()
                VStack(spacing:0) {
                    ForEach(rows) { event in
                        EventRow(event:event,wide:true)
                        if event.id != rows.last?.id { Divider() }
                    }
                }.surface()
            }
        } else if !strip.isEmpty {
            Text("All day & due · \(strip.count)").sectionLabel()
            VStack(spacing:0) {
                ForEach(strip) { event in EventRow(event:event) }
            }.surface()
        }
        if day.privateCount > 0 {
            Button { Task { await model.unlock() } } label: {
                Label("\(day.privateCount) private tasks",systemImage:"lock")
                    .frame(maxWidth:.infinity,alignment:.leading).padding().surface()
            }.foregroundStyle(Color.muted)
        }
        if today { TrackerCheckIns() }
        if !timed.isEmpty || !today {
            if wide { Text("Schedule").sectionLabel() }
            Timeline(day:day,events:timed)
        }
    }
}

struct EventRow: View {
    @Environment(Planner.self) var model
    var event: PlanEvent
    var compact = false
    var wide = false
    @State private var deleting = false
    @State private var offset:CGFloat = 0
    var body: some View {
        if let task = model.state.item(event.taskId) {
            HStack(spacing:0) {
                Button { model.toggle([task.id],complete:!event.done,occurrence:event.occurrenceId) } label: {
                    Image(systemName:event.done ? "checkmark.circle.fill" : "circle").font(.system(size:20,weight:.light))
                        .foregroundStyle(event.done ? Color.moss : Color.muted).frame(width:40,height:44)
                }.accessibilityLabel((event.done ? "Reopen " : "Complete ") + task.title)
                Button { model.path.append(.item(task.id)) } label: {
                    if wide {
                        HStack {
                            Text(task.title).font(.bodyText(17)).foregroundStyle(event.done ? Color.muted : Color.ink).strikethrough(event.done)
                            if !event.blockedBy.isEmpty { Image(systemName:"link").foregroundStyle(Color.muted) }
                            Spacer()
                            if !event.done && event.start.overdue(at:model.now) {
                                Text("Overdue · " + event.start.localDate.label("EEE")).font(.bodyText(13,bold:true)).foregroundStyle(Color.signal)
                                    .padding(.horizontal,10).padding(.vertical,5).background(Color.signal.opacity(0.09),in:Capsule())
                            } else if event.start.time != nil {
                                Text(event.start.label(model.now,model.state.settings.timeFormat)).font(.bodyText(14)).foregroundStyle(Color.muted)
                            } else if let folder = model.state.folder(task.listId) {
                                Text(folder.name).chip()
                            } else { Text("All day").font(.bodyText(14)).foregroundStyle(Color.muted) }
                        }.padding(.trailing,8).frame(maxWidth:.infinity,minHeight:44,alignment:.leading).contentShape(Rectangle())
                    } else {
                        VStack(alignment:.leading,spacing:2) {
                            Text(task.title).font(.bodyText(compact ? 14 : 16,bold:compact)).foregroundStyle(Color.ink).strikethrough(event.done).lineLimit(compact ? 1 : 3)
                            HStack(spacing:4) {
                                if event.kind == "deadline" { Image(systemName:"flag") }
                                if event.occurrenceId != nil { Image(systemName:"repeat").foregroundStyle(Color.plum) }
                                if event.missed > 0 { Text("\(event.missed) missed").foregroundStyle(Color.signal) }
                                if !event.blockedBy.isEmpty { Label("\(event.blockedBy.count)",systemImage:"link") }
                                if event.overlap { Text("Overlap").foregroundStyle(Color.signal) }
                                if compact { Text(event.start.localDate.label(model.state.settings.timeFormat == "24" ? "HH:mm" : "h:mm a")) }
                                else { Text(event.start.label(model.now,model.state.settings.timeFormat)) }
                                if event.minutes > 0 { Text("· \(event.minutes.durationLabel)") }
                            }.font(.bodyText(12)).lineLimit(1).foregroundStyle(Color.muted)
                        }.frame(maxWidth:.infinity,minHeight:44,alignment:.leading).contentShape(Rectangle())
                    }
                }
                if event.occurrenceId != nil || event.block != nil {
                    Menu { actions } label: { Image(systemName:"ellipsis").frame(width:38,height:44) }.accessibilityLabel("Options for \(task.title)")
                }
            }.padding(.vertical,compact ? 0 : 5).padding(.trailing,6)
            .contextMenu { actions }
            .offset(x:offset)
            .background(alignment:.trailing) { if offset < -24 { Button("Skip") { skip() }.padding(.horizontal,8) } }
            .simultaneousGesture(DragGesture(minimumDistance:25).onEnded { value in
                if event.occurrenceId != nil && abs(value.translation.width) > abs(value.translation.height) {
                    withAnimation { offset = value.translation.width < -25 ? -60 : 0 }
                }
            })
            .confirmationDialog("Delete repeating task",isPresented:$deleting,titleVisibility:.visible) {
                Button("This one",role:.destructive) { model.changeOccurrence(event,status:"canceled") }
                Button("This and future",role:.destructive) {
                    if let key = event.occurrenceId { model.send("setRepeat",["id":task.id,"scope":"future","occurrenceId":key],toast:"Future occurrences removed") }
                }
                Button("All",role:.destructive) { model.send("deleteTasks",["ids":[task.id]],toast:"Task deleted") }
            }
        }
    }
    func skip() { offset = 0; model.changeOccurrence(event,status:"skipped") }
    @ViewBuilder var actions: some View {
        if let block = event.block { Button("Edit work block") { model.modal = .block(event.taskId,block,event.occurrenceId) } }
        if event.occurrenceId != nil {
            if !event.done {
                Button("Skip this occurrence") { skip() }
                Button("Postpone") { model.modal = .postpone(event) }
            }
            Button("Delete",role:.destructive) { deleting = true }
        }
    }
}

struct Timeline: View {
    @Environment(Planner.self) var model
    let day:PlanDay
    let events:[PlanEvent]
    @ScaledMetric private var scale:CGFloat = 63
    func startMinute(_ event:PlanEvent) -> Int {
        let date = event.start.localDate
        guard Dates.day(date) == day.date else { return 0 }
        return Calendar.current.component(.hour,from:date)*60 + Calendar.current.component(.minute,from:date)
    }
    var body: some View {
        let start = min(8,events.map { startMinute($0)/60 }.min() ?? 8)
        let end = min(24,max(18,events.map { (startMinute($0)+max(45,$0.minutes)+59)/60 }.max() ?? 18))
        let now = Calendar.current.dateComponents([.hour,.minute],from:model.now)
        let minute = (now.hour ?? 0)*60 + (now.minute ?? 0)
        let slots = placements()
        ZStack(alignment:.topLeading) {
            Rectangle().fill(LinearGradient(colors:[Color.wash,Color.plum.opacity(0.17)],startPoint:.top,endPoint:.bottom))
                .frame(width:5,height:CGFloat(end-start)*scale).padding(.leading,52)
            ForEach(start...end,id:\.self) { hour in
                HStack(spacing:14) {
                    Text(hourLabel(hour)).font(.bodyText(11,bold:true)).foregroundStyle(Color.muted).monospacedDigit().frame(width:49,alignment:.leading)
                    Rectangle().fill(Color.line).frame(height:0.6)
                }.offset(y:CGFloat(hour-start)*scale-6)
            }
            ForEach(slots) { slot in
                EventRow(event:slot.event,compact:true)
                    .frame(minHeight:max(45,min(slot.available,CGFloat(slot.event.minutes)*scale/60)),alignment:.top)
                    .background(Color.sheet).overlay(alignment:.leading) { Rectangle().fill(slot.event.done ? Color.moss : Color.action).frame(width:3) }
                    .clipShape(RoundedRectangle(cornerRadius:10)).shadow(color:Color.ink.opacity(0.07),radius:2,y:1)
                    .padding(.leading,67 + CGFloat(slot.lane)*12)
                    .offset(y:slot.top - CGFloat(start)*scale)
            }
            if day.date == Dates.day(model.now) && minute >= start*60 && minute < end*60 {
                HStack(spacing:0) {
                    Circle().fill(Color.action).frame(width:8,height:8)
                    Color.action.frame(height:1)
                    Text(model.now.label("HH:mm")).font(.bodyText(10,bold:true)).monospacedDigit().padding(3).foregroundStyle(Color.white).background(Color.action,in:Capsule())
                }.padding(.leading,50).offset(y:CGFloat(minute-start*60)*scale/60-10).allowsHitTesting(false)
            }
        }.frame(height:max(CGFloat(end-start)*scale+18,(slots.last?.top ?? 0)-CGFloat(start)*scale+54),alignment:.top).padding(.top,8)
    }
    struct Slot:Identifiable { let event:PlanEvent; let top:CGFloat; let lane:Int; var available:CGFloat = .infinity; var id:String { event.id } }
    func placements() -> [Slot] {
        var slots:[Slot] = []
        for e in events.sorted(by:{ startMinute($0) < startMinute($1) }) {
            let top = max(CGFloat(startMinute(e))*scale/60,(slots.last?.top ?? -50)+48)
            if let last = slots.indices.last { slots[last].available = max(45,top-slots[last].top-3) }
            slots.append(Slot(event:e,top:top,lane:e.overlap ? 1 : 0))
        }
        return slots
    }
    func hourLabel(_ hour:Int) -> String {
        if model.state.settings.timeFormat == "24" { return String(format:"%02d:00",hour%24) }
        return "\(hour%12 == 0 ? 12 : hour%12) \(hour%24 < 12 ? "AM":"PM")"
    }
}
