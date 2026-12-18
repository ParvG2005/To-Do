import SwiftUI

struct TodayScreen: View {
    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(Planner.self) var model
    @Environment(\.dynamicTypeSize) private var typeSize
    /// 0 = never chosen, 1 = expanded, 2 = collapsed. Until the person chooses, a long pile starts collapsed.
    @AppStorage("today.overdue.expanded") private var overdueChoice = 0
    private func todayTitle(report: PlanReport, due: Int) -> some View {
        VStack(alignment:.leading,spacing:4) {
            Text(model.now.label("EEEE")).sectionLabel()
            // One line, shrinking if it must: a date never splits inside a word.
            Text(model.now.label("d MMMM"))
                .font(.head()).tracking(-0.6).lineLimit(1).minimumScaleFactor(0.5)
            Text("\(report.minutes.durationLabel) planned · \(due) due").font(.bodyText(14)).foregroundStyle(Color.muted)
        }
    }
    @ViewBuilder private var headerButtons: some View {
        Menu { HistoryButtons() } label: { Image(systemName:"ellipsis").frame(width:44,height:44) }.accessibilityLabel("More")
            .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
        Button { model.path.append(.settings) } label: { Image(systemName:"gearshape").font(.title3).frame(width:44,height:44) }.accessibilityLabel("Settings")
            // Glyphs in fixed 44 pt targets: past the largest standard size they would grow into each other.
            .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
    }
    var body: some View {
        let report = model.report(model.now,model.now)
        let late = report.overdue
        let day = report.days.first
        let expanded = overdueChoice == 0 ? late.count <= Self.overdueAutoCollapse : overdueChoice == 1
        // The shared plan's definition (also used by Android): every deadline plus date-only occurrences.
        let due = report.due ?? day?.due ?? report.deadlines
        ScrollView {
            VStack(alignment:.leading,spacing:22) {
                // At accessibility text sizes the date gets the full width (buttons above it), so "December"
                // never breaks mid-word next to More and Settings.
                if sizeClass != .regular && typeSize.isAccessibilitySize {
                    HStack { Spacer(); headerButtons }.foregroundStyle(Color.ink)
                    todayTitle(report: report, due: due).foregroundStyle(Color.ink)
                } else {
                HStack(alignment:.top) {
                    if sizeClass == .regular {
                        VStack(alignment:.leading,spacing:6) {
                            Text("Today").font(.head(34))
                            Text(model.now.label("EEE d MMM")).font(.bodyText(15)).foregroundStyle(Color.muted)
                        }
                        Spacer()
                        Button { model.capture() } label: { Text("⌘N  New task").chip() }
                    } else {
                        todayTitle(report: report, due: due)
                        Spacer()
                    }
                    headerButtons
                }.foregroundStyle(Color.ink)
                }
                if sizeClass != .regular && !late.isEmpty {
                    Button { overdueChoice = expanded ? 2 : 1 } label: {
                        HStack { Text("Overdue · \(late.count)"); Spacer(); Image(systemName:expanded ? "chevron.up":"chevron.down") }
                            .font(.bodyText(13,bold:true)).textCase(.uppercase).foregroundStyle(Color.signal)
                            .frame(minHeight:44).contentShape(Rectangle())
                    }.accessibilityValue(expanded ? "Expanded" : "Collapsed")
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
                            // Only offered when there is a template to start from; otherwise it led to an empty screen.
                            if !model.state.templates.isEmpty {
                                Button("Start from a template") { model.path.append(.templates) }.foregroundStyle(Color.blueInk).font(.bodyText(16,bold:true)).frame(minHeight:44)
                            }
                        }.anchorPreference(key: AssistantAvoidance.self, value: .bounds) { $0 }
                    }.padding(24).surface().frame(maxWidth:400).frame(maxWidth:.infinity).padding(.top,48)
                }
                OrbClearance()
            }.padding(20)
        }.background(Color.paper)
    }
}

extension TodayScreen {
    /// More overdue items than this start collapsed, so today's plan stays above the fold.
    static let overdueAutoCollapse = 3
}

struct InboxScreen: View {
    @Environment(Planner.self) var model
    @ViewBuilder private func inboxTitle(_ count: Int) -> some View {
        if count == 0 { Text("Inbox · 0").sectionLabel() }
        else { VStack(alignment:.leading) { Text("Inbox").font(.head()); Text("\(count) unfiled").foregroundStyle(Color.muted) } }
    }
    @ViewBuilder private func inboxActions(_ empty: Bool) -> some View {
        Button { model.path.append(.search) } label: { Image(systemName:"magnifyingglass").frame(width:44,height:44) }.accessibilityLabel("Search")
        if !empty { Button("Select") { model.selecting = true } }
        Menu { HistoryButtons() } label: { Image(systemName:"ellipsis").frame(width:44,height:44) }.accessibilityLabel("More")
    }
    var body: some View {
        let items = model.state.roots(nil).openFirst
        VStack(spacing:0) {
            if model.selecting { SelectionHeader(items:items).padding(.horizontal,20) }
            else {
                // Title beside the actions while both fit whole; at large text sizes the actions go above the
                // title so "Inbox" and "unfiled" never break inside a word.
                ViewThatFits(in:.horizontal) {
                    HStack { inboxTitle(items.count).fixedSize(); Spacer(); inboxActions(items.isEmpty) }
                    VStack(alignment:.leading,spacing:4) {
                        HStack { Spacer(); inboxActions(items.isEmpty) }
                        inboxTitle(items.count)
                    }
                }.padding(.horizontal,20).padding(.vertical,12)
            }
            if items.isEmpty {
                Divider()
                Spacer()
                NoTasks(icon:"tray",title:"Inbox zero",message:"New captures land here until you file them.",button:"Capture") { model.capture() }
                Spacer()
            } else {
                // Each row is its own card (like Today's overdue rows): a swipe slides the whole rounded card,
                // so no square corner of a shared grouped section is exposed while the actions are open.
                Text("Swipe right to file · Left to schedule").font(.bodyText(13)).foregroundStyle(Color.muted)
                    .frame(maxWidth:.infinity,alignment:.leading).padding(.horizontal,20).padding(.bottom,4)
                List {
                    ForEach(items) { item in
                        TaskLine(item:item)
                            .padding(.leading,6).padding(.trailing,4)
                            .swipeActions(edge:.leading,allowsFullSwipe:true) {
                                // First action = full-swipe action: "Swipe right to file" files it.
                                Button { model.modal = .move([item.id]) } label: { Label("File",systemImage:"folder") }.tint(.action)
                                Button { model.toggle([item.id],complete:!item.done) } label: { Label(item.done ? "Reopen":"Complete",systemImage:"checkmark") }.tint(.moss)
                            }
                            .swipeActions(edge:.trailing) {
                                Button { model.modal = .schedule([item.id]) } label: { Label("Schedule",systemImage:"calendar") }.tint(.moss)
                            }
                            .listRowInsets(EdgeInsets(top:4,leading:20,bottom:4,trailing:20))
                            .listRowSeparator(.hidden)
                            .listRowBackground(RoundedRectangle(cornerRadius:12).fill(Color.sheet)
                                .overlay(RoundedRectangle(cornerRadius:12).stroke(Color.line,lineWidth:0.7))
                                .padding(.horizontal,20).padding(.vertical,4))
                    }
                }.listStyle(.plain).scrollContentBackground(.hidden)
            }
        }.background(Color.paper)
    }
}
struct TaskGroup: View {
    @Environment(Planner.self) var model
    var items: [Item]
    var nested = false
    var query = ""
    var body: some View {
        let outline = nested && items.contains { !model.state.children($0.id).isEmpty }
        VStack(spacing:0) {
            ForEach(items) { item in
                if item.id != items.first?.id { Divider() }
                if nested { Branch(item:item,depth:0,outline:outline) }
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
                .alignmentGuide(.listRowSeparatorLeading) { $0[.leading] }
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
    /// Icon + text with fixed spacing. A plain Label would pick up List's icon column inside the Inbox list,
    /// pushing the text right and moving that row's separator (walkthrough #32).
    func meta(_ text:String,_ icon:String) -> some View {
        HStack(spacing:5) { Image(systemName:icon).imageScale(.small).accessibilityHidden(true); Text(text) }
            .accessibilityElement(children:.combine)
    }
    @ViewBuilder var metadata: some View {
        if !item.blockedBy.isEmpty { meta("Blocked by \(item.blockedBy.count)","link") }
        if item.repeatRule != nil { Image(systemName:"repeat").foregroundStyle(Color.plum).accessibilityLabel("Repeats") }
        if let due = item.deadline {
            meta(due.label(model.now,model.state.settings.timeFormat),"flag")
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
