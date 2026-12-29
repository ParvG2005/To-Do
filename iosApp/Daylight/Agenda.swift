import SwiftUI

struct TodayScreen: View {
    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(Planner.self) var model
    var body: some View {
        let report = model.report(model.now,model.now)
        let late = report.overdue
        let day = report.days.first
        let missed = model.focus.missed
        let scrolls = model.folded("timeline") != true && day.map { day in
            DayContent.showsTimeline(day,today:true,behind:!late.isEmpty)
                && Timeline.nowLine(DayContent.timed(day,today:true,now:model.now),on:day.date,now:model.now,awake:model.prefs.awake) != nil
        } ?? false
        // The shared plan's definition (also used by Android): every deadline plus date-only occurrences.
        let due = report.due ?? day?.due ?? report.deadlines
        ScrollViewReader { proxy in
        ScrollView {
            VStack(alignment:.leading,spacing:22) {
                let wide = sizeClass == .regular
                TitleBar(words:wide ? "Today" : model.now.label("d MMMM"),size:wide ? 34 : 32) {
                    Text(model.greeting).sectionText()
                    if wide {
                        Text("Today").font(.head(34))
                        Text(model.now.label("EEE d MMM")).font(.bodyText(15)).foregroundStyle(Color.muted)
                    } else {
                        Text(model.now.label("d MMMM")).font(.head()).tracking(-0.6).fixedSize(horizontal:false,vertical:true)
                        LengthText("\(model.now.label("EEEE")) · \(report.minutes.durationLabel) planned · \(due) due").font(.bodyText(14)).foregroundStyle(Color.muted)
                    }
                } actions: {
                    if wide { Button { model.capture() } label: { Text("⌘N  New task").chip() }.padding(.trailing,8) }
                    Menu {
                        Button("Start from a template",systemImage:"doc.on.doc") { model.path.append(.templates) }
                        HistoryButtons()
                    } label: { Image(systemName:"ellipsis").frame(width:44,height:44) }.accessibilityLabel("More")
                    Button { model.path.append(.settings) } label: { Image(systemName:"gearshape").font(.title3).frame(width:44,height:44) }.accessibilityLabel("Settings")
                }
                let behind = (late + missed).contains { !$0.locked }
                ForEach(parts(late:late,day:day,jumps:scrolls || behind),id:\.first) { group in
                    // What belongs together stands closer than the sections of the page.
                    if group.count > 1 { VStack(alignment:.leading,spacing:8) { ForEach(group,id:\.self) { part($0,report,day,scrolls:scrolls,behind:behind,proxy) } } }
                    else { ForEach(group,id:\.self) { part($0,report,day,scrolls:scrolls,behind:behind,proxy) } }
                }
                if day?.events.isEmpty != false && late.isEmpty && (day?.privateCount ?? 0) == 0 && report.unscheduled.isEmpty && missed.isEmpty && !model.state.tracking.progress.contains(where:{ $0.due }) {
                    VStack(spacing:16) {
                        Image(systemName:"sunrise").font(.system(size:32)).foregroundStyle(Color.blueInk).frame(width:64,height:64).background(Color.wash,in:Circle())
                        Text("A clear day").font(.head(24))
                        Text(!model.state.tasks.isEmpty ? "Nothing is planned for this day." : sizeClass == .regular ? "Capture anything. It stays on this device — no account, no sign-up." : "Capture anything. It stays on this iPhone — no account, no sign-up.")
                            .multilineTextAlignment(.center).foregroundStyle(Color.muted).lineSpacing(3)
                        VStack(spacing: 16) {
                            Button { model.capture() } label: {
                                Label(model.state.tasks.isEmpty ? "Capture your first task" : "Capture a task",systemImage:"plus").fullButton()
                            }.accessibilityIdentifier("FirstCapture")
                            Button("Start from a template") { model.path.append(.templates) }.foregroundStyle(Color.blueInk).font(.bodyText(16,bold:true)).frame(minHeight:44)
                        }.anchorPreference(key: AssistantAvoidance.self, value: .bounds) { [$0] }
                    }.padding(24).surface().frame(maxWidth:400).frame(maxWidth:.infinity).padding(.top,48)
                }
                OrbClearance()
            }.padding(20)
        }.background(Color.paper)
        }
    }
    /// The sections of Today in the person's order, without the empty ones. Neighbours that belong together form one group.
    private func parts(late:[PlanEvent],day:PlanDay?,jumps:Bool) -> [[String]] {
        var order = model.prefs.sections.map(\.id).filter { id in
            switch id {
            case "next": model.focus.current != nil || model.focus.next != nil
            case "routine": model.showsRoutines
            case "overdue": !late.isEmpty
            case "missed": !model.focus.missed.isEmpty
            default: true
            }
        }
        // Both on one line above the piles, so neither moves when a pile opens.
        if jumps { order.insert("jump",at:order.firstIndex { $0 != "next" && $0 != "routine" } ?? order.count) }
        let together = [["next","routine","jump"],["overdue","missed"]]
        return order.reduce(into:[[String]]()) { groups,id in
            if let last = groups.last?.last, together.contains(where:{ $0.contains(last) && $0.contains(id) }) { groups[groups.count-1].append(id) }
            else { groups.append([id]) }
        }
    }
    @ViewBuilder private func part(_ id:String,_ report:PlanReport,_ day:PlanDay?,scrolls:Bool,behind:Bool,_ proxy:ScrollViewProxy) -> some View {
        switch id {
        case "next":
            if model.folded(id) != nil { FoldHeading(section:id,title:"Now and next") }
            if model.folded(id) != true { FocusCard(focus:model.focus) }
        case "routine":
            if model.folded(id) != nil { FoldHeading(section:id,title:"Routines") }
            if model.folded(id) != true { Routines(day:day) }
        case "jump":
            let jump = Button { withAnimation { proxy.scrollTo(Timeline.nowAnchor,anchor:UnitPoint(x:0.5,y:1.0/3)) } } label: {
                Label("Jump to now",systemImage:"arrow.down").font(.type(.labelLg)).foregroundStyle(Color.blueInk)
                    .frame(minHeight:44).contentShape(Rectangle())
            }
            ViewThatFits(in:.horizontal) {
                HStack { if scrolls { jump }; Spacer(minLength:12); if behind { catchUp } }
                VStack(alignment:.leading,spacing:4) { if scrolls { jump }; if behind { catchUp } }
            }
        case "overdue":
            if sizeClass != .regular { pile(id,"Overdue",report.overdue,.signal) }
            else if let day { DayContent(day:day,today:true,overdue:report.overdue,only:id) }
        case "missed": pile(id,"Missed work",model.focus.missed,.muted)
        case "unscheduled": UnscheduledTray(ids:model.focus.tray(report.unscheduled),today:true)
        default: if let day { DayContent(day:day,today:true,overdue:report.overdue,only:id) }
        }
    }
    private var catchUp: some View {
        Button { model.modal = .catchUp } label: {
            Label("Catch up",systemImage:"arrow.uturn.forward").font(.type(.labelLg)).foregroundStyle(Color.blueInk)
                .padding(.horizontal,16).frame(minHeight:44).background(Color.wash,in:Capsule())
        }
    }
    /// Work that fell behind: a heading that opens and closes its rows.
    @ViewBuilder private func pile(_ id:String, _ title:String, _ events:[PlanEvent], _ tint:Color) -> some View {
        // Until the person chooses, a long pile starts collapsed.
        let expanded = model.folded(id).map(!) ?? (events.count <= Self.overdueAutoCollapse)
        Button { model.fold(id,expanded) } label: {
            HStack {
                Text("\(title) · \(Text("\(events.count)").foregroundStyle(tint))")
                Spacer()
                Image(systemName:expanded ? "chevron.up":"chevron.down")
            }.sectionText().frame(minHeight:44).contentShape(Rectangle())
        }.accessibilityAddTraits(.isHeader).accessibilityValue(expanded ? "Expanded" : "Collapsed")
        if expanded {
            // Clipped, so a row swiped aside for Skip stays inside the panel.
            LazyVStack(spacing:0) {
                ForEach(events) { event in
                    if event.id != events.first?.id { Divider() }
                    EventRow(event:event)
                }
            }.clipShape(RoundedRectangle(cornerRadius:12)).surface()
        }
    }
}

/// Now & Next: what to work on, and what comes after it.
struct FocusCard: View {
    let focus: TodayFocus
    var body: some View {
        if focus.current != nil || focus.next != nil {
            VStack(spacing:0) {
                if let event = focus.current { FocusRow(event:event,now:true) }
                if focus.current != nil && focus.next != nil { Divider() }
                if let event = focus.next { FocusRow(event:event,now:false) }
            }.surface()
        }
    }
}
private struct FocusRow: View {
    @Environment(Planner.self) var model
    @Environment(\.dynamicTypeSize) private var textSize
    @ScaledMetric(relativeTo:.callout) private var column: CGFloat = 42
    let event: PlanEvent
    let now: Bool
    var body: some View {
        let title = event.locked ? "Private" : model.state.item(event.taskId)?.title
        if let title {
            let stacked = textSize.isAccessibilitySize
            let layout = stacked ? AnyLayout(VStackLayout(alignment:.leading,spacing:2)) : AnyLayout(HStackLayout(alignment:.firstTextBaseline,spacing:8))
            let format = model.state.settings.timeFormat
            HStack(spacing:0) {
                Button {
                    if event.locked { Task { await model.unlock() } } else { model.path.append(.item(event.taskId)) }
                } label: {
                    layout {
                        Text(now ? "Now" : "Next").font(.type(.labelLg)).foregroundStyle(now ? Color.blueInk : Color.muted)
                            .frame(width:stacked ? nil : column,alignment:.leading)
                        VStack(alignment:.leading,spacing:3) {
                            HStack(spacing:6) {
                                Text(title).font(.bodyText(16,bold:now)).foregroundStyle(event.locked ? Color.muted : Color.ink)
                                    .lineLimit(stacked ? nil : 2).multilineTextAlignment(.leading)
                                if event.locked { Image(systemName:"lock").imageScale(.small).foregroundStyle(Color.muted).accessibilityHidden(true) }
                                if !event.blockedBy.isEmpty {
                                    Image(systemName:"link").imageScale(.small).foregroundStyle(Color.muted)
                                        .accessibilityLabel("Blocked by \(event.blockedBy.count)")
                                }
                            }
                            LengthText(now ? event.remaining(model.now,format) : event.upcoming(model.now,format))
                                .font(.bodyText(14)).monospacedDigit().foregroundStyle(Color.muted).multilineTextAlignment(.leading)
                        }
                    }.padding(.vertical,11).padding(.leading,14).frame(maxWidth:.infinity,minHeight:56,alignment:.leading).contentShape(Rectangle())
                }.accessibilityHint(event.locked ? "Unlocks Private" : "")
                if now && !event.locked {
                    Button { model.toggle([event.taskId],complete:true,occurrence:event.occurrenceId) } label: {
                        Image(systemName:"circle").iconFont(24,weight:.light).foregroundStyle(Color.blueInk).frame(width:52,height:56)
                    }.accessibilityLabel("Complete \(title)")
                }
            }.buttonStyle(.borderless)
        }
    }
}

/// Moves overdue items and missed work to a new date in one change.
struct CatchUpSheet: View {
    @Environment(Planner.self) var model
    @Environment(\.dismiss) var dismiss
    @Environment(\.dynamicTypeSize) private var textSize
    @State private var overdue = [PlanEvent]()
    @State private var missed = [PlanEvent]()
    @State private var left = Set<String>()
    @State var choosing = false
    @State private var date = Date()
    @State private var time: Date?
    /// In the order shown, so work moved to today keeps it.
    private var chosen: [PlanEvent] { (overdue + missed).filter { !left.contains($0.id) } }
    var body: some View {
        let large = textSize.isAccessibilitySize
        NavigationStack {
            ScrollView {
                VStack(alignment:.leading,spacing:18) {
                    Text("Work moves to the new date. A deadline changes only if it has passed.").font(.bodyText(14)).foregroundStyle(Color.muted)
                    if large { actions }
                    group("Overdue",overdue)
                    group("Missed work",missed)
                }.padding(20)
            }.background(Color.paper)
                .safeAreaInset(edge:.bottom,spacing:0) {
                    if !large { actions.padding(.horizontal,20).padding(.vertical,12).background(Color.paper).overlay(alignment:.top) { Divider() } }
                }
                .navigationTitle("Catch up").navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement:.cancellationAction) { Button("Cancel") { dismiss() } }
                    ToolbarItem(placement:.primaryAction) {
                        let every = Set((overdue + missed).map(\.id)), all = left.isDisjoint(with:every)
                        if !every.isEmpty { Button(all ? "Clear" : "Select all") { left = all ? every : [] } }
                    }
                }
        }.onAppear {
            date = model.now.daysLater(1)
            load()
        }.onChange(of:model.state.unlocked) { load() }
    }
    private func load() {
        overdue = model.report(model.now,model.now).overdue.filter { !$0.locked }
        missed = model.focus.missed.filter { !$0.locked }
    }
    @ViewBuilder private func group(_ title:String, _ events:[PlanEvent]) -> some View {
        if !events.isEmpty {
            VStack(alignment:.leading,spacing:10) {
                Text("\(title) · \(events.count)").sectionLabel()
                VStack(spacing:0) {
                    ForEach(events) { event in
                        if event.id != events.first?.id { Divider().padding(.leading,48) }
                        row(event)
                    }
                }.surface()
            }
        }
    }
    @ViewBuilder private func row(_ event:PlanEvent) -> some View {
        if let task = model.state.item(event.taskId) {
            let on = !left.contains(event.id)
            Button { if on { left.insert(event.id) } else { left.remove(event.id) } } label: {
                HStack(spacing:4) {
                    Image(systemName:on ? "checkmark.circle.fill" : "circle").iconFont(22,weight:.light)
                        .foregroundStyle(on ? Color.blueInk : Color.muted).frame(width:44,height:44)
                    VStack(alignment:.leading,spacing:3) {
                        Text(task.title).foregroundStyle(Color.ink)
                        LengthText(Self.detail(event,model.now,model.state.settings.timeFormat)).font(.bodyText(13)).foregroundStyle(Color.muted)
                    }.multilineTextAlignment(.leading)
                }.padding(.vertical,8).padding(.trailing,12).frame(maxWidth:.infinity,minHeight:56,alignment:.leading).contentShape(Rectangle())
            }.buttonStyle(.plain).accessibilityAddTraits(on ? .isSelected : [])
        }
    }
    static func detail(_ event:PlanEvent, _ now:Date, _ format:String) -> String {
        var parts = [event.start.label(now,format)]
        if event.minutes > 0 { parts.append(event.minutes.durationLabel) }
        if event.missed > 1 { parts.append("Latest of \(event.missed) missed") }
        return parts.joined(separator:" · ")
    }
    private var actions: some View {
        let count = chosen.count
        return VStack(spacing:10) {
            Text(count == 1 ? "1 selected" : "\(count) selected").font(.type(.labelLg)).foregroundStyle(Color.muted)
            if choosing {
                DatePicker("Date",selection:$date,in:model.now...,displayedComponents:.date)
                Toggle("Set a time",isOn:Binding(get:{ time != nil },set:{ time = $0 ? Due.firstTime(on:date,now:model.now) : nil }))
                if let chosenTime = time {
                    DatePicker("Time",selection:Binding(get:{ chosenTime },set:{ time = $0 }),displayedComponents:.hourAndMinute)
                }
                Button { move(date,time:time.map { $0.label("HH:mm") }) } label: { Text("Move to \(date.label("EEE d MMM"))").fullButton() }
                Button("Back") { choosing = false }.font(.type(.titleMd)).foregroundStyle(Color.blueInk).frame(minHeight:44)
            } else {
                let choices = Group {
                    Button { move(model.now) } label: { Text("Later today").fixedSize().tonalButton() }
                    Button { move(model.now.daysLater(1)) } label: { Text("Tomorrow").fixedSize().tonalButton() }
                    Button { choosing = true } label: { Text("Choose date").fixedSize().tonalButton() }
                }
                ViewThatFits(in:.horizontal) {
                    HStack(spacing:8) { choices }
                    VStack(spacing:8) { choices }
                }
            }
        }.disabled(count == 0).opacity(count == 0 ? 0.5 : 1)
    }
    private func move(_ day:Date, time:String? = nil) {
        if model.catchUp(chosen,to:day,time:time) { dismiss() }
    }
}

extension TodayScreen {
    /// More overdue items than this start collapsed, so today's plan stays above the fold.
    static let overdueAutoCollapse = 3
}

struct InboxScreen: View {
    @Environment(Planner.self) var model
    var body: some View {
        let items = model.state.roots(nil).openFirst, gap:CGFloat = model.compact ? 2 : 4
        VStack(spacing:0) {
            if model.selecting { SelectionHeader(items:items).padding(.horizontal,20) }
            else {
                TitleBar(words:"Inbox") {
                    if items.isEmpty { Text("Inbox · 0").sectionLabel().frame(minHeight:44) }
                    else { Text("Inbox").font(.head()); Text("\(items.count) unfiled").foregroundStyle(Color.muted) }
                } actions: {
                    Button { model.path.append(.search) } label: { Image(systemName:"magnifyingglass").frame(width:44,height:44) }.accessibilityLabel("Search")
                    if !items.isEmpty { Button { model.selecting = true } label: { Text("Select").foregroundStyle(Color.blueInk).frame(minHeight:44).contentShape(Rectangle()) } }
                    Menu { HistoryButtons() } label: { Image(systemName:"ellipsis").frame(width:44,height:44) }.accessibilityLabel("More")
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
                if let hint = model.prefs.swipeHint {
                    Text(hint).font(.bodyText(13)).foregroundStyle(Color.muted)
                        .frame(maxWidth:.infinity,alignment:.leading).padding(.horizontal,20).padding(.bottom,4)
                }
                List {
                    ForEach(items) { item in
                        let chosen = model.selecting && model.selected.contains(item.id)
                        TaskLine(item:item,wash:false)
                            .padding(.leading,6).padding(.trailing,4)
                            .swipeActions(edge:.leading,allowsFullSwipe:true) {
                                // First action = full-swipe action: "Swipe right to file" files it.
                                SwipeButtons(what:model.prefs.right,item:item,completes:true)
                            }
                            .swipeActions(edge:.trailing) { SwipeButtons(what:model.prefs.left,item:item) }
                            .listRowInsets(EdgeInsets(top:gap,leading:20,bottom:gap,trailing:20))
                            .listRowSeparator(.hidden)
                            .listRowBackground(RoundedRectangle(cornerRadius:12).fill(chosen ? Color.wash : Color.sheet)
                                .overlay(RoundedRectangle(cornerRadius:12).stroke(Color.line,lineWidth:0.7))
                                .padding(.horizontal,20).padding(.vertical,gap))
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
        let outline = nested && items.contains { model.hasSteps($0.id) }
        // A list can hold thousands of tasks, so only the rows near the screen are drawn.
        LazyVStack(spacing:0) {
            ForEach(items) { item in
                VStack(spacing:0) {
                    if item.id != items.first?.id { Divider() }
                    if nested { Branch(item:item,depth:0,outline:outline) }
                    else { TaskLine(item:item,query:query) }
                }
            }
        }.clipShape(RoundedRectangle(cornerRadius:12)).surface()
    }
}
struct TaskLine: View {
    @Environment(Planner.self) var model
    let item: Item
    var query = ""
    /// False where the row around this line shows the selection, so it covers the full width.
    var wash = true
    /// What a project or Search adds to the row.
    var extra = LineExtra()
    var body: some View {
        let selected = model.selected.contains(item.id)
        let late = item.deadline?.overdue(at:model.now) == true && !item.done
        HStack(spacing:1) {
            Button {
                if model.selecting { select() } else { model.toggle([item.id],complete:!item.done) }
            } label: {
                Image(systemName:(model.selecting ? selected:item.done) ? "checkmark.circle.fill" : item.completed > 0 && !model.selecting ? "minus.circle" : "circle")
                    .iconFont(22,weight:.light)
                    .foregroundStyle(model.selecting && selected ? Color.blueInk : !model.selecting && item.done ? Color.moss : late ? Color.signal : Color.muted)
                    .frame(width:44,height:model.compact ? 44 : 48)
            }.accessibilityLabel(model.selecting ? "Select \(item.title)" : item.done ? "Reopen \(item.title)" : "Complete \(item.title)")
                .disabled(model.isArchived)
            Button {
                if model.selecting { select() } else if let open = extra.open { open() } else { model.path.append(.item(item.id)) }
            } label: {
                VStack(alignment:.leading,spacing:5) {
                    HStack {
                        Text(highlight).strikethrough(item.done).foregroundStyle(item.done ? Color.muted:Color.ink)
                            .multilineTextAlignment(.leading)
                        if item.priority != "none" {
                            PriorityBars(value:item.priority)
                        }
                    }
                    let words = searchWords(query)
                    // The part of its notes or links that was found.
                    if words.contains(where:{ !item.title.holds($0) }), let part = ([item.notes] + item.links).lazy.compactMap({ excerpt($0,words) }).first {
                        Text(Self.marked(part,words)).font(.bodyText(13)).foregroundStyle(Color.muted).lineLimit(2).multilineTextAlignment(.leading)
                    }
                    ViewThatFits(in:.horizontal) {
                        HStack(spacing:8) { metadata }
                        Wrap { metadata }
                    }.font(.bodyText(13)).foregroundStyle(Color.muted)
                }.padding(.vertical,model.compact ? 4 : 11).frame(maxWidth:.infinity,minHeight:model.compact ? 44 : 56,alignment:.leading).contentShape(Rectangle())
                .alignmentGuide(.listRowSeparatorLeading) { $0[.leading] }
            }.modifier(extra)
        }.opacity(item.blockedBy.isEmpty ? 1 : 0.72).buttonStyle(.borderless).padding(.trailing,8)
            .background(wash && model.selecting && selected ? Color.wash : Color.clear)
            .contextMenu {
                if !model.isArchived && !model.selecting {
                    Button(item.done ? "Reopen" : "Complete",systemImage:"checkmark") { model.swipe(.complete,item) }
                    Button("Add step", systemImage:"plus") { if let add = extra.addStep { add() } else { model.modal = .capture(item.listId,item.id,false) } }
                    if !item.done { Button("Start focus",systemImage:"timer") { model.focusOn(item) } }
                    ForEach(extra.actions) { action in Button(action.title,systemImage:action.icon,action:action.run) }
                    Button("File or nest",systemImage:"folder") { model.modal = .move([item.id]) }
                    if model.repeatingParent(item.id) == nil {
                        Button("Deadline",systemImage:"flag") { model.modal = .deadline([item.id]) }
                        Button("Work on it",systemImage:"clock") { model.modal = .schedule([item.id]) }
                    }
                    Button("Save as template",systemImage:"doc.on.doc") { model.taskToTemplate(item.id) }
                    Button("Delete",systemImage:"trash",role:.destructive) { model.send("deleteTasks",["ids":[item.id]],toast:"Task deleted") }
                }
            }
    }
    var highlight: AttributedString {
        Self.marked(item.title,searchWords(query))
    }
    static func marked(_ text:String,_ words:[String]) -> AttributedString {
        var result = AttributedString(text)
        for place in text.places(of:words) {
            guard let range = Range(place,in:result) else { continue }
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
        if let planned = model.plannedText(item) { meta(planned,"clock") }
        if let due = item.deadline {
            let soon = item.dueSoon == true
            meta(model.dueText(due,soon:soon),"flag")
                .foregroundStyle(!item.done && due.overdue(at:model.now) ? Color.signal : soon ? Color.ink : Color.muted)
        }
        if item.total > 1 || model.hasSteps(item.id) { Text("\(item.completed) of \(item.total)").monospacedDigit() }
        if let length = item.estimateMin { LengthText(length.durationLabel) }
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
    @State private var deleting = false
    @State private var ranking = false
    static func question(_ count:Int) -> String { count == 1 ? "Delete 1 task?" : "Delete \(count) tasks?" }
    static func deleted(_ count:Int) -> String { count == 1 ? "Task deleted" : "\(count) tasks deleted" }
    var body: some View {
        let ids = model.state.tasks.map(\.id).filter(model.selected.contains)
        ViewThatFits(in:.horizontal) {
            HStack(spacing:4) { first(ids); second(ids) }
            // Large text: two rows, so no label is cut.
            VStack(spacing:8) {
                HStack(spacing:4) { first(ids) }
                HStack(spacing:4) { second(ids) }
            }
            Wrap(spacing:4) { first(ids); second(ids) }
        }.disabled(ids.isEmpty).opacity(ids.isEmpty ? 0.5:1).padding(.vertical,6).padding(.horizontal,4).surface().padding(10)
            .confirmationDialog(Self.question(ids.count),isPresented:$deleting,titleVisibility:.visible) {
                Button("Delete",role:.destructive) { model.send("deleteTasks",["ids":ids],toast:Self.deleted(ids.count)) }
                Button("Cancel",role:.cancel) {}
            }
            .confirmationDialog("Priority",isPresented:$ranking,titleVisibility:.visible) {
                ForEach(["high","medium","low","none"],id:\.self) { value in Button(value.capitalized) { model.setPriority(ids,value) } }
                Button("Cancel",role:.cancel) {}
            }
    }
    @ViewBuilder private func first(_ ids:[String]) -> some View {
        action("File","folder") { model.modal = .move(ids) }
        action("Deadline","flag") { model.modal = .deadline(ids) }
        action("Work on it","clock") { model.modal = .schedule(ids) }
    }
    @ViewBuilder private func second(_ ids:[String]) -> some View {
        action("Complete","checkmark.circle") { model.toggle(ids,complete:true) }
        action("Tag","tag") { model.modal = .tags(ids) }
        action("Priority","exclamationmark.circle") { ranking = true }
        action("Delete","trash") { deleting = true }
    }
    func action(_ label:String,_ icon:String,_ perform:@escaping () -> Void) -> some View {
        Button(action:perform) { VStack { Image(systemName:icon); Text(label).font(.bodyText(11,bold:true)).lineLimit(1).fixedSize() }
            .frame(maxWidth:.infinity,minHeight:44).foregroundStyle(label == "Delete" ? Color.signal : Color.ink).contentShape(Rectangle()) }
    }
}
