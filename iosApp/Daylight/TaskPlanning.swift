import SwiftUI

struct BlockFields: View {
    @Environment(Planner.self) var model
    @Binding var block:WorkBlock
    var body: some View {
        Toggle("All day",isOn:Binding(get:{block.time == nil},set:{ all in
            block.time = all ? nil : "09:00"; block.zone = all ? nil : TimeZone.current.identifier; block.epochMillis = nil
        }))
        DatePicker("Start",selection:Binding(get:{ block.start.localDate },set:{ date in
            block.date = Dates.day(date); block.epochMillis = nil
            if block.time != nil { block.time = date.label("HH:mm"); block.zone = TimeZone.current.identifier }
        }),displayedComponents:block.time == nil ? [.date] : [.date,.hourAndMinute])
        .clockFormat(model.state.settings.timeFormat)
        if block.time == nil { Stepper("\(block.days) days",value:$block.days,in:1...366) }
        else {
            HStack {
                Text("Minutes")
                TextField("Minutes",value:$block.durationMin,format:.number).numberKeys(decimal: false).multilineTextAlignment(.trailing)
                Stepper("Duration",value:$block.durationMin,in:1...525600,step:5).labelsHidden()
            }
        }
    }
}
/// Work on a task, apart from its deadline.
struct WorkControls: View {
    @Environment(Planner.self) var model
    @Binding var block:WorkBlock?
    let due:Due?
    var body: some View {
        Toggle("Work on it",isOn:Binding(get:{ block != nil },set:{ block = $0 ? model.suggestWork(before:due) : nil }))
        if let current = block {
            BlockFields(block:Binding(get:{ block ?? current },set:{ block = $0 }))
            LateWork(block:current,due:due)
        }
    }
}
/// A note, never a stop: some work does run past its deadline.
struct LateWork: View {
    @Environment(Planner.self) var model
    let block:WorkBlock
    let due:Due?
    var days:TemplateDays?
    var body: some View {
        if let due, block.end > due.closes {
            Label("Ends after the deadline, " + model.inline(due,days),systemImage:"info.circle").font(.bodyText(13)).foregroundStyle(Color.muted)
                .frame(maxWidth:.infinity,alignment:.leading)
        }
    }
}
struct BlockEditor: View {
    @Environment(Planner.self) var model
    @Environment(\.dismiss) var dismiss
    let ids:[String]
    var original:WorkBlock?
    var occurrence:String?
    @State private var block = WorkBlock.new(Date())
    @State private var first:WorkBlock?
    @State private var scope = false
    @State private var deleting = false
    var existing:Bool { original?.id.isEmpty == false }
    /// The earliest deadline this work should end before. Each date of a repeating task has its own.
    var due:Due? { ids.compactMap { model.deadline($0,occurrence:occurrence)?.deadline }.min { $0.closes < $1.closes } }
    var warning:Bool {
        model.state.dependencies.filter { ids.contains($0.to) }.contains { edge in
            guard let task = model.state.item(edge.from), !task.done else { return false }
            let start = block.start.localDate
            if let deadline = task.deadline, deadline.localDate > start { return true }
            return task.blocks.contains { b in
                (b.time == nil ? b.start.localDate.daysLater(b.days) : b.start.localDate.addingTimeInterval(Double(b.durationMin)*60)) > start
            }
        }
    }
    var body: some View {
        EditorForm(title:existing ? "Edit work block" : "Work on it",enabled:block.durationMin > 0,save:{
            deleting = false
            if occurrence != nil { scope = true; return false }
            return commit("all")
        },changed:first != nil && block != first,isPrivate:!model.state.isPublic(ids)) {
            Section("Work block") { BlockFields(block:$block); LateWork(block:block,due:due) }
            if warning { Label("A prerequisite is scheduled to finish after this starts.",systemImage:"link").foregroundStyle(Color.signal) }
            if existing {
                Button("Delete block",role:.destructive) {
                    deleting = true
                    if occurrence != nil { scope = true }
                    else if commit("all") { dismiss() }
                }
            }
        }.onAppear { block = original ?? model.suggestWork(before:due); first = block }
        .confirmationDialog("Change repeating task",isPresented:$scope,titleVisibility:.visible) {
            Button("This one") { if commit("one") { dismiss() } }
            Button("This and future") { if commit("future") { dismiss() } }
            Button("All") { if commit("all") { dismiss() } }
            Button("Cancel",role:.cancel) {}
        } message: { Text("Which occurrences should this change apply to?") }
    }
    func commit(_ scope:String) -> Bool {
        if !existing { return model.send("scheduleBlocks",["ids":ids,"block":block.payload],toast:"Work scheduled") }
        var fields:[String:Any] = ["id":ids[0],"scope":scope]
        fields["occurrenceId"] = occurrence
        if deleting { fields["blockId"] = block.id } else { fields["block"] = block.payload }
        return model.send(deleting ? "deleteBlock" : "editBlock",fields,toast:deleting ? "Block removed" : "Block updated")
    }
}
struct PostponeEditor: View {
    @Environment(Planner.self) var model
    let event:PlanEvent
    @State var date = Date()
    @State private var first:Date?
    var body: some View {
        EditorForm(title:"Postpone",enabled:true,save:{
            model.changeOccurrence(event,status:"postponed",start:Dates.due(date,timed:event.start.time != nil))
            return model.error == nil
        },changed:first != nil && date != first,isPrivate:!model.state.isPublic([event.taskId])) {
            Section {
                DatePicker("Move to",selection:$date,displayedComponents:event.start.time == nil ? [.date] : [.date,.hourAndMinute])
                    .clockFormat(model.state.settings.timeFormat)
            } footer: { if let note = model.postponeNote(event) { Text(note) } }
        }.onAppear { date = Self.defaultDate(for:event.start.localDate,now:model.now); first = date }
        .presentationDetents([.medium])
    }
    /// A missed occurrence (before today) moves to tomorrow at its own time of day; otherwise to the next day.
    static func defaultDate(for occurrence:Date, now:Date, calendar:Calendar = .current) -> Date {
        let today = calendar.startOfDay(for:now)
        guard occurrence < today else { return calendar.date(byAdding:.day,value:1,to:occurrence) ?? occurrence }
        let tomorrow = calendar.date(byAdding:.day,value:1,to:today) ?? today
        let time = calendar.dateComponents([.hour,.minute],from:occurrence)
        return calendar.date(bySettingHour:time.hour ?? 0,minute:time.minute ?? 0,second:0,of:tomorrow) ?? tomorrow
    }
}
extension Planner {
    /// Separate work time moves on its own. A repeat with only a deadline moves that deadline.
    func postponeNote(_ event:PlanEvent) -> String? {
        guard let date = event.occurrenceId, let due = deadline(event.taskId,occurrence:date)?.deadline else { return nil }
        return blocks(event.taskId,occurrence:date).isEmpty ? "The deadline moves with it." : "The deadline stays \(shortDay(due))."
    }
}
struct TaskPlanning: View {
    @Environment(Planner.self) var model
    let item:Item
    var body: some View {
        if model.state.repeatingParent(item.id) == nil { schedule }
        if item.warning { Label("Scheduled before a prerequisite finishes",systemImage:"exclamationmark.triangle").foregroundStyle(Color.signal) }
        if item.reopenedPrerequisite { Label("A prerequisite was reopened",systemImage:"link").foregroundStyle(Color.muted) }
        TaskReminders(item: item)
        relationship(true)
        relationship(false)
    }
    @ViewBuilder var schedule: some View {
        Text("Schedule").sectionLabel()
        VStack(spacing:0) {
            ForEach(item.blocks) { block in
                Button { model.modal = .block(item.id,block,item.nextOccurrenceId) } label: {
                    HStack {
                        Image(systemName:"clock")
                        Text(block.start.label(model.now,model.state.settings.timeFormat))
                        Spacer()
                        LengthText(block.time == nil ? "All day" : block.durationMin.durationLabel)
                    }.frame(minHeight:48)
                }
                Divider()
            }
            Button { model.modal = .schedule([item.id]) } label: { Label("Add work block",systemImage:"plus").frame(maxWidth:.infinity,minHeight:48,alignment:.leading) }
            Divider()
            Button { model.modal = .repeatTask(item.id) } label: {
                HStack { Label("Repeat",systemImage:"repeat"); Spacer(); Text(item.repeatRule.map { $0.paused(on:Dates.day(model.now)) ? "Paused" : model.label($0) } ?? "Never"); Image(systemName:"chevron.right") }.frame(minHeight:48)
            }
            if let key = item.nextOccurrenceId {
                let date = String(key.split(separator:"@").last?.prefix(10) ?? "")
                let event = PlanEvent(taskId:item.id,kind:"occurrence",occurrenceId:key,start:Due(date:date,time:key.contains("T") ? String(key.suffix(5)) : nil),minutes:0,missed:item.missed,overlap:false,done:false,blockedBy:item.blockedBy,status:"open")
                Divider()
                HStack {
                    Text("Next · " + (date.planDate?.label("EEE d MMM") ?? date)).font(.bodyText(14)); Spacer()
                    Menu {
                        Button("Skip this occurrence") { model.changeOccurrence(event,status:"skipped") }
                        Button("Postpone") { model.modal = .postpone(event) }
                    } label: { Image(systemName:"ellipsis").frame(width:44,height:44) }.accessibilityLabel("Occurrence options")
                }
            }
        }.padding(.horizontal,14).surface().disabled(model.isArchived)
    }
    @ViewBuilder func relationship(_ upstream:Bool) -> some View {
        let edges = model.state.dependencies.filter { upstream ? $0.to == item.id : $0.from == item.id }
        let ids = edges.map { upstream ? $0.from : $0.to }
        HStack {
            Label(upstream ? "Blocked by" : "Blocks",systemImage:"link").sectionLabel()
            Spacer()
            if !model.isArchived {
                Button { model.modal = .links(item.id,upstream) } label: { Image(systemName:"plus").frame(width:44,height:44) }
                    .accessibilityLabel(upstream ? "Add prerequisite" : "Add dependent")
            }
        }
        if upstream && (!ids.isEmpty || item.readyToStart) { ReadySwitch(item: item) }
        if !ids.isEmpty {
            VStack(spacing:0) {
                ForEach(ids,id:\.self) { other in
                    HStack {
                        if let target = model.state.item(other) {
                            TaskLine(item:target)
                            if !model.isArchived {
                                Button { model.send("removeDependency",["from":upstream ? other : item.id,"to":upstream ? item.id : other],toast:"Link removed") } label: {
                                    Image(systemName:"xmark").iconFont(13,weight:.semibold).foregroundStyle(Color.muted)
                                        .frame(width:28,height:28).background(Color.tray,in:Circle()).frame(width:44,height:44)
                                }.accessibilityLabel("Remove link to \(target.title)")
                            }
                        } else { Button("Private task") { Task { await model.unlock() } }.frame(minHeight:44) }
                    }
                }
            }.surface()
        }
    }
}
struct LinkEditor: View {
    @Environment(Planner.self) var model
    @Environment(\.dismiss) var dismiss
    let id:String
    let prerequisites:Bool
    @State private var query = ""
    var body: some View {
        NavigationStack {
            let tasks = model.state.linkable(to:id,matching:query)
            List {
                if tasks.isEmpty { Text("No matching tasks").foregroundStyle(Color.muted) }
                ForEach(tasks) { task in
                    Button {
                        if model.send("addDependency",["from":prerequisites ? task.id : id,"to":prerequisites ? id : task.id],toast:"Link added") { dismiss() }
                    } label: { VStack(alignment:.leading) { Text(task.title); Text(model.state.folder(task.listId)?.name ?? "Inbox").foregroundStyle(Color.muted).font(.bodyText(13)) }.multilineTextAlignment(.leading) }
                }
            }.navigationTitle(prerequisites ? "Blocked by" : "Blocks").searchable(text:$query)
                .toolbar { Button("Cancel") { dismiss() } }
        }
    }
}
struct BlockedDialog: View {
    @Environment(Planner.self) var model
    let action:BlockedAction
    var body: some View {
        ZStack {
            Color.black.opacity(0.34).ignoresSafeArea().onTapGesture { model.blockedAction = nil }
            VStack(spacing:13) {
                Image(systemName:"link").foregroundStyle(Color.muted)
                Text("Complete anyway?").font(.head(22)).multilineTextAlignment(.center)
                Text(action.reason(model.state)).multilineTextAlignment(.center)
                Text("The override is saved in your history.").font(.bodyText(14)).foregroundStyle(Color.muted).multilineTextAlignment(.center)
                Divider()
                if let task = action.blocker(model.state) {
                    Button { model.view(task.id) } label: { Text("View prerequisite").tonalButton() }.accessibilityHint("Opens \(task.title)")
                    Button { model.work(on:task.id) } label: { Text("Work on prerequisite").tonalButton() }.accessibilityHint("Plans time for \(task.title)")
                }
                Button {
                    model.blockedAction = nil
                    if action.finishing { model.finish(action.ids,overrideBlocked:true) }
                    else { model.toggle(action.ids,complete:true,confirmed:true,occurrence:action.occurrence,overrideBlocked:true) }
                } label: { Text("Complete anyway").fullButton() }
                Button { model.blockedAction = nil } label: { Text("Cancel").frame(maxWidth:.infinity,minHeight:44).contentShape(Rectangle()) }
            }.padding(20).surface().frame(maxWidth:360).padding(24).accessibilityAddTraits(.isModal)
        }
    }
}
