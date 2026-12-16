import SwiftUI

struct TodayScreen: View {
    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(Planner.self) var model
    @State private var expanded = true
    var body: some View {
        let report = model.report(model.now,model.now)
        let late = report.overdue
        let day = report.days.first
        ScrollView {
            VStack(alignment:.leading,spacing:22) {
                HStack(alignment:.top) {
                    if sizeClass == .regular {
                        VStack(alignment:.leading,spacing:6) {
                            Text("Today").font(.head(34))
                            Text(model.now.label("EEE d MMM")).font(.bodyText(15)).foregroundStyle(Color.muted)
                        }
                        Spacer()
                        Button { model.capture() } label: { Text("⌘N  New task").chip() }
                    } else {
                        VStack(alignment:.leading,spacing:4) {
                            Text(model.now.label("EEEE")).sectionLabel()
                            Text(model.now.label("d MMMM"))
                                .font(.head()).tracking(-0.6).fixedSize(horizontal:false,vertical:true)
                            Text("\(report.minutes.durationLabel) planned · \(report.deadlines) due").font(.bodyText(14)).foregroundStyle(Color.muted)
                        }
                        Spacer()
                    }
                    Menu { HistoryButtons() } label: { Image(systemName:"ellipsis").frame(width:44,height:44) }.accessibilityLabel("More")
                    Button { model.path.append(.settings) } label: { Image(systemName:"gearshape").font(.title3).frame(width:44,height:44) }.accessibilityLabel("Settings")
                }.foregroundStyle(Color.ink)
                if sizeClass != .regular && !late.isEmpty {
                    Button { expanded.toggle() } label: {
                        HStack { Text("Overdue · \(late.count)"); Spacer(); Image(systemName:expanded ? "chevron.up":"chevron.down") }
                            .font(.bodyText(13,bold:true)).textCase(.uppercase).foregroundStyle(Color.signal)
                    }
                    if expanded { ForEach(late) { EventRow(event:$0).surface() } }
                }
                if let day { DayContent(day:day,today:true,overdue:late) }
                UnscheduledTray(ids:report.unscheduled)
                if day?.events.isEmpty != false && late.isEmpty && (day?.privateCount ?? 0) == 0 && report.unscheduled.isEmpty && !model.state.tracking.progress.contains(where:{ $0.due }) {
                    VStack(spacing:16) {
                        Image(systemName:"sunrise").font(.system(size:32)).foregroundStyle(Color.blueInk).frame(width:64,height:64).background(Color.wash,in:Circle())
                        Text("A clear day").font(.head(24))
                        Text(sizeClass == .regular ? "Capture anything. It stays on this device — no account, no sign-up." : "Capture anything. It stays on this iPhone — no account, no sign-up.")
                            .multilineTextAlignment(.center).foregroundStyle(Color.muted).lineSpacing(3)
                        VStack(spacing: 16) {
                            Button { model.capture() } label: {
                                Label(model.state.tasks.isEmpty ? "Capture your first task" : "Capture a task",systemImage:"plus").fullButton()
                            }.accessibilityIdentifier("FirstCapture")
                            Button("Start from a template") { model.path.append(.templates) }.foregroundStyle(Color.blueInk).font(.bodyText(16,bold:true)).frame(minHeight:44)
                        }.anchorPreference(key: AssistantAvoidance.self, value: .bounds) { $0 }
                    }.padding(24).surface().frame(maxWidth:400).frame(maxWidth:.infinity).padding(.top,48)
                }
                OrbClearance()
            }.padding(20)
        }.background(Color.paper)
    }
}

struct InboxScreen: View {
    @Environment(Planner.self) var model
    var body: some View {
        let items = model.state.roots(nil)
        VStack(spacing:0) {
            if model.selecting { SelectionHeader(items:items).padding(.horizontal,20) }
            else {
                HStack {
                    if items.isEmpty { Text("Inbox · 0").sectionLabel() }
                    else { VStack(alignment:.leading) { Text("Inbox").font(.head()); Text("\(items.count) unfiled").foregroundStyle(Color.muted) } }
                    Spacer()
                    Button { model.path.append(.search) } label: { Image(systemName:"magnifyingglass").frame(width:44,height:44) }.accessibilityLabel("Search")
                    if !items.isEmpty { Button("Select") { model.selecting = true } }
                    Menu { HistoryButtons() } label: { Image(systemName:"ellipsis").frame(width:44,height:44) }.accessibilityLabel("More")
                }.padding(.horizontal,20).padding(.vertical,12)
            }
            if items.isEmpty {
                Divider()
                Spacer()
                NoTasks(icon:"tray",title:"Inbox zero",message:"New captures land here until you file them.",button:"Capture") { model.capture() }
                Spacer()
            } else {
                List {
                    Section {
                        ForEach(items) { item in
                            TaskLine(item:item)
                                .swipeActions(edge:.leading,allowsFullSwipe:false) {
                                    Button { model.modal = .move([item.id]) } label: { Label("File",systemImage:"folder") }.tint(.action)
                                    Button { model.toggle([item.id],complete:!item.done) } label: { Label(item.done ? "Reopen":"Complete",systemImage:"checkmark") }.tint(.moss)
                                }
                                .swipeActions(edge:.trailing) {
                                    Button { model.modal = .schedule([item.id]) } label: { Label("Schedule",systemImage:"calendar") }.tint(.moss)
                                }
                                .listRowInsets(EdgeInsets(top:0,leading:6,bottom:0,trailing:12)).listRowBackground(Color.sheet)
                        }
                    } header: { Text("Swipe right to file · Left to schedule").textCase(nil).font(.bodyText(13)) }
                }.scrollContentBackground(.hidden)
            }
        }.background(Color.paper)
    }
}
struct TaskGroup: View {
    var items: [Item]
    var nested = false
    var query = ""
    var body: some View {
        VStack(spacing:0) {
            ForEach(items) { item in
                if item.id != items.first?.id { Divider() }
                if nested { Branch(item:item,depth:0) }
                else { TaskLine(item:item,query:query) }
            }
        }.surface()
    }
}
struct TaskLine: View {
    @Environment(Planner.self) var model
    let item: Item
    var query = ""
    var body: some View {
        let selected = model.selected.contains(item.id)
        let late = item.deadline?.overdue(at:model.now) == true && !item.done
        HStack(spacing:1) {
            Button {
                if model.selecting { select() } else { model.toggle([item.id],complete:!item.done) }
            } label: {
                Image(systemName:(model.selecting ? selected:item.done) ? "checkmark.circle.fill" : item.completed > 0 && !model.selecting ? "minus.circle" : "circle")
                    .font(.system(size:22,weight:.light))
                    .foregroundStyle(model.selecting && selected ? Color.blueInk : !model.selecting && item.done ? Color.moss : late ? Color.signal : Color.muted)
                    .frame(width:44,height:48)
            }.accessibilityLabel(model.selecting ? "Select \(item.title)" : item.done ? "Reopen \(item.title)" : "Complete \(item.title)")
                .disabled(model.isArchived)
            Button {
                if model.selecting { select() } else { model.path.append(.item(item.id)) }
            } label: {
                VStack(alignment:.leading,spacing:5) {
                    HStack {
                        Text(highlight).strikethrough(item.done).foregroundStyle(item.done ? Color.muted:Color.ink)
                            .multilineTextAlignment(.leading)
                        if item.priority != "none" {
                            PriorityBars(value:item.priority)
                        }
                    }
                    ViewThatFits(in:.horizontal) {
                        HStack(spacing:8) { metadata }
                        VStack(alignment:.leading,spacing:3) { metadata }
                    }.font(.bodyText(13)).foregroundStyle(Color.muted)
                }.padding(.vertical,11).frame(maxWidth:.infinity,minHeight:56,alignment:.leading).contentShape(Rectangle())
            }
        }.opacity(item.blockedBy.isEmpty ? 1 : 0.72).buttonStyle(.borderless).padding(.trailing,8)
            .background(model.selecting && selected ? Color.wash : Color.clear)
            .contextMenu {
                if !model.isArchived && !model.selecting {
                    Button("Add step", systemImage:"plus") { model.modal = .capture(item.listId,item.id,false) }
                    Button("File or nest",systemImage:"folder") { model.modal = .move([item.id]) }
                    Button("Schedule",systemImage:"calendar") { model.modal = .schedule([item.id]) }
                    Button("Save as template",systemImage:"doc.on.doc") { model.send("saveTemplate",["id":item.id],toast:"Template saved") }
                    Button("Delete",systemImage:"trash",role:.destructive) { model.send("deleteTasks",["ids":[item.id]],toast:"Task deleted") }
                }
            }
    }
    var highlight: AttributedString {
        var result = AttributedString(item.title)
        if !query.isEmpty, let range = result.range(of:query,options:.caseInsensitive) {
            result[range].backgroundColor = .wash
            result[range].foregroundColor = .blueInk
        }
        return result
    }
    @ViewBuilder var metadata: some View {
        if !item.blockedBy.isEmpty { Label("Blocked by \(item.blockedBy.count)",systemImage:"link") }
        if item.repeatRule != nil { Image(systemName:"repeat").foregroundStyle(Color.plum).accessibilityLabel("Repeats") }
        if let due = item.deadline {
            Label(due.label(model.now,model.state.settings.timeFormat),systemImage:"flag")
                .foregroundStyle(!item.done && due.overdue(at:model.now) ? Color.signal : Color.muted)
        }
        if item.total > 1 || !model.state.children(item.id).isEmpty { Text("\(item.completed) of \(item.total)").monospacedDigit() }
        if let tag = item.tags.first { Text("#" + tag).padding(.horizontal,6).background(Color.tray,in:Capsule()) }
    }
    func select() {
        if !model.selected.insert(item.id).inserted { model.selected.remove(item.id) }
    }
}
struct PriorityBars: View {
    let value: String
    var body: some View {
        HStack(alignment:.bottom,spacing:2) {
            ForEach(1...(value == "high" ? 3 : value == "medium" ? 2 : 1),id:\.self) { n in
                Capsule().frame(width:3,height:CGFloat(4*n))
            }
        }.foregroundStyle(Color.muted).accessibilityLabel(value + " priority")
    }
}
struct SelectionHeader: View {
    @Environment(Planner.self) var model
    var items: [Item]
    var body: some View {
        let ids = Set(items.map(\.id))
        let all = ids.isSubset(of:model.selected)
        HStack {
            Button(all ? "Clear" : "Select all") { model.selected = all ? [] : ids }
            Spacer()
            Text("\(model.selected.count) selected").font(.bodyText(18,bold:true))
            Spacer()
            Button("Done") { model.deselect() }
        }.frame(minHeight:48)
    }
}
struct BatchBar: View {
    @Environment(Planner.self) var model
    var body: some View {
        let ids = model.state.tasks.map(\.id).filter(model.selected.contains)
        HStack {
            action("File","folder") { model.modal = .move(ids) }
            action("Schedule","calendar") { model.modal = .schedule(ids) }
            action("Complete","checkmark.circle") { model.toggle(ids,complete:true) }
            action("Tag","tag") { model.modal = .tags(ids) }
            action("Delete","trash") { model.send("deleteTasks",["ids":ids],toast:"\(ids.count) tasks deleted") }
        }.disabled(ids.isEmpty).opacity(ids.isEmpty ? 0.5:1).padding(.vertical,6).surface().padding(10)
    }
    func action(_ label:String,_ icon:String,_ perform:@escaping () -> Void) -> some View {
        Button(action:perform) { VStack { Image(systemName:icon); Text(label).font(.bodyText(11,bold:true)).minimumScaleFactor(0.75) }
            .frame(maxWidth:.infinity,minHeight:44).foregroundStyle(label == "Delete" ? Color.signal : Color.ink) }
    }
}
