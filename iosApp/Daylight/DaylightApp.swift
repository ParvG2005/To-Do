import SwiftUI

@main struct DaylightApp: App {
    @UIApplicationDelegateAdaptor(DaylightDelegate.self) private var delegate
    @State private var model: Planner
    init() {
        let files = FileManager.default
        let group = Bundle.main.object(forInfoDictionaryKey: "DaylightGroup") as? String
        let folder = group.flatMap { files.containerURL(forSecurityApplicationGroupIdentifier:$0) } ??
            files.urls(for:.applicationSupportDirectory,in:.userDomainMask)[0]
        try? files.createDirectory(at:folder,withIntermediateDirectories:true,
                                   attributes:[.protectionKey:FileProtectionType.completeUntilFirstUserAuthentication])
        let testing = ProcessInfo.processInfo.arguments.contains("-ui-testing")
        let name = testing ? (UserDefaults.standard.string(forKey:"ui-store") ?? "ui-\(UUID())") + ".sqlite" : "Daylight.sqlite"
        // Each test starts like a first launch, unless it opens a library it made before.
        if testing && !files.fileExists(atPath:folder.appending(path:name).path) { Creation.resetLayout(); Routine.reset() }
        #if DEBUG
        if testing && ProcessInfo.processInfo.arguments.contains("-ui-sample") && !files.fileExists(atPath:folder.appending(path:name).path) {
            SampleLibrary.build(folder.appending(path:name).path)
        }
        if testing && ProcessInfo.processInfo.arguments.contains("-ui-trackers") && !files.fileExists(atPath:folder.appending(path:name).path) {
            TrackerSample.build(folder.appending(path:name).path)
        }
        // What an earlier run of a test saved can have happened days ago.
        if testing { LibraryAge.move(folder.appending(path:name).path,days:UserDefaults.standard.integer(forKey:"ui-age")) }
        if testing { LibraryAge.focus(folder.appending(path:name).path,minutes:UserDefaults.standard.integer(forKey:"ui-focus-age")) }
        #endif
        let planner = Planner(path:folder.appending(path:name).path)
        // The question for a name is only in the way of tests that are not about it.
        planner.asksName = !testing || ProcessInfo.processInfo.arguments.contains("-ui-welcome")
        planner.adoptOldRoutines()
        planner.openChosenTab()
        _model = State(initialValue:planner)
        planner.reminders.connect(planner)
        planner.publishesSystemData = name == "Daylight.sqlite" && ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] == nil
        SurfaceBridge.databasePath = folder.appending(path:name).path
        SurfaceBridge.open = { [weak planner] url in planner?.openSurface(url) }
        SurfaceBridge.didMutate = { [weak planner] in
            guard let planner else { return }
            planner.reload()
            planner.updateSurfaces()
            await planner.reminders.refresh()
        }
        FocusSurface.isOn = planner.publishesSystemData
        FocusSurface.changed = { [weak planner] in planner?.focusChanged($0) }
    }
    var body: some Scene {
        WindowGroup { RootScreen().environment(model).preferredColorScheme(model.theme) }
    }
}
extension UIWindow {
    open override func motionEnded(_ motion: UIEvent.EventSubtype, with event: UIEvent?) {
        if motion == .motionShake { NotificationCenter.default.post(name:.daylightShake,object:nil) }
        else { super.motionEnded(motion,with:event) }
    }
}
extension Notification.Name {
    static let daylightShake = Notification.Name("Daylight.shake")
}

struct RootScreen: View {
    @Environment(Planner.self) var model
    @Environment(\.scenePhase) var phase
    @State private var barHeight: CGFloat = 130
    @State private var captureDock: CGRect?
    var body: some View {
        @Bindable var model = model
        NavigationStack(path:$model.path) {
            Group {
                switch model.tab {
                case .today: TodayScreen()
                case .plan: PlanScreen()
                case .track: TrackScreen()
                case .inbox: InboxScreen()
                case .lists: FoldersScreen()
                }
            }
            .modifier(AboveBar())
            .background { KeepsPlace(tab:model.tab,restart:model.restarts[model.tab] ?? 0,model:model).id(model.tab) }
            .toolbar(.hidden,for:.navigationBar)
            .navigationDestination(for:Page.self) { route in
                Group {
                    switch route {
                    case .folder(let id): FolderScreen(id:id)
                    case .item(let id): DetailScreen(id:id)
                    case .settings: PreferencesScreen()
                    case .pro: ProScreen()
                    case .backup: BackupScreen()
                    case .notifications: NotificationSettings()
                    case .healthAccess: HealthAccessScreen()
                    case .memory: MemoryScreen()
                    case .capacity: CapacityScreen()
                    case .arrange: ArrangementScreen()
                    case .trash: TrashScreen()
                    case .archive: ArchiveScreen()
                    case .tracker(let id): TrackDetail(id:id)
                    case .trackExcuses(let id): TrackExcuses(id:id)
                    case .templates: TemplatesScreen()
                    case .template(let id): TemplateScreen(id:id)
                    case .search: SearchScreen()
                    case .tags: TagsScreen()
                    case .profile: ProfileScreen()
                    case .goals: GoalsScreen()
                    case .goal(let id): GoalScreen(id:id)
                    case .progress(let ask): ProgressScreen(ask)
                    case let .progressTasks(what,ask): ProgressTasksScreen(what:what,asked:ask)
                    case .smart(let id): SmartListScreen(id:id)
                    case .smartFilter(let id): SmartFilterScreen(id:id)
                    case .project(let id): ProjectScreen(id:id)
                    case .ready(let ids): ReadyScreen(ids:ids)
                    case .focus: FocusScreen()
                    }
                }.modifier(AboveBar()).background(Color.paper.ignoresSafeArea()).toolbar(.hidden,for:.navigationBar)
            }
            .background(Color.paper.ignoresSafeArea())
        }
        .statusBarBackdrop()
        // Not a safe-area inset: a navigation stack doesn't pass that on to its pages, so each page leaves the room itself.
        .overlay(alignment:.bottom) {
            BottomBar(dock: $captureDock).onGeometryChange(for: CGFloat.self) { $0.size.height } action: { barHeight = $0 }
                .overlay(alignment:.top) { DragPreview(top:false).alignmentGuide(.top) { $0[.bottom] } }
        }
        .overlay(alignment:.top) { DragPreview(top:true) }
        // A sheet's keyboard would lift the page behind it, and the bar with it.
        .ignoresSafeArea(.keyboard,edges:model.path.last?.takesTyping == true ? [] : .bottom)
        .modifier(AssistantSurface(barHeight: barHeight, dock: captureDock))
        .environment(\.bottomBar,barHeight)
        .frame(maxWidth:760).frame(maxWidth:.infinity)
        .background(Color.paper.ignoresSafeArea())
        .font(.bodyText()).foregroundStyle(Color.ink).tint(.blueInk)
        .sheet(item:$model.modal) { modal in
            Group {
                switch modal {
                case let .capture(list,parent,mic): CaptureSheet(list:list,parent:parent,mic:mic)
                case .folder(let id): FolderEditor(id:id)
                case .edit(let item): EditItemSheet(item:item)
                case .schedule(let ids): BlockEditor(ids:ids)
                case let .block(id,block,occurrence): BlockEditor(ids:[id],original:block,occurrence:occurrence)
                case .repeatTask(let id): TaskRepeatEditor(id:id)
                case let .links(id,prerequisites): LinkEditor(id:id,prerequisites:prerequisites)
                case .postpone(let event): PostponeEditor(event:event)
                case .memory(let setup): MemoryEditor(setup:setup)
                case .trackStart: TrackStart()
                case .catchUp: CatchUpSheet()
                case .shift(let event): MoveSheet(event:event)
                case let .overlap(clash,date): WarningSheet(date:date,clash:clash)
                case .over(let date): WarningSheet(date:date)
                case .priorities: PrioritySheet()
                case .evening: EveningSheet()
                case .trackEdit(let t): TrackEdit(original:t)
                case .trackLog(let config): TrackLog(context:config)
                case let .trackDay(id,date): TrackDaySheet(id:id,date:date)
                case .trackAmounts(let id): AmountsSheet(id:id)
                case .pickTemplate(let lists): TemplateSourcePicker(lists:lists)
                case .editTemplate(let id): TemplateEditor(id:id)
                case .editProfile: ProfileEditor()
                case .editGoal(let id): GoalEditor(id:id)
                case .length(let id): LengthSheet(id:id)
                case .focusStart(let start): FocusStartSheet(start:start)
                case .focusMore: FocusMoreSheet()
                default: ActionSheetContent(modal:modal)
                }
            }.font(.bodyText()).foregroundStyle(Color.ink).tint(.blueInk)
                .presentationBackground(Color.paper).presentationDragIndicator(.visible)
                .privacyShield(phase).errorAlert(model,active:true)
        }
        .sheet(isPresented: Binding(get: { model.modal == nil && !model.welcoming && model.reminders.explain }, set: { value in
            if !value && model.reminders.explain { model.reminders.permissionChoice(false) }
        })) { NotificationPrimer().privacyShield(phase) }
        .errorAlert(model,active:model.modal == nil)
        .confirmationDialog("Complete all unfinished steps?",isPresented:Binding(get:{ !model.toConfirm.isEmpty }, set:{ if !$0 { model.toConfirm = [] } }),titleVisibility:.visible, presenting:model.toConfirm) { ids in
            Button("Complete all") { model.toggle(ids,complete:true,confirmed:true,occurrence:model.confirmationOccurrence) }
            Button("Cancel",role:.cancel) {}
        } message: { _ in Text("Every unfinished step will be marked done. You can undo this.") }
        .confirmationDialog("Finish this project?",isPresented:Binding(get:{ model.finishing != nil },set:{ if !$0 { model.finishing = nil } }),titleVisibility:.visible,presenting:model.finishing) { question in
            Button("Finish") { model.finish(question.ids) }
            Button("Cancel",role:.cancel) {}
        } message: { Text($0.message) }
        .alert("Undo the last change?",isPresented:$model.askingUndo) {
            Button("Undo") { model.undo() }
            Button("Cancel",role:.cancel) {}
        }
        .overlay { if let action = model.blockedAction { BlockedDialog(action:action).font(.bodyText()).foregroundStyle(Color.ink).tint(.blueInk) } }
        .onChange(of:model.path) { model.deselect() }
        .onChange(of:model.lock.isUnlocked) { model.syncPrivacy() }
        .onChange(of:phase,initial:true) {
            model.lock.sceneChanged(phase,delaySeconds:model.state.settings.lockDelay)
            if phase == .active { model.reload(); model.reminders.requestRefresh(); model.updateSurfaces(); model.pendingRoutes(); model.opened() }
            if phase == .background { model.left() }
        }
        .modifier(SystemActions()).modifier(FocusWatch())
        .clockFormat(model.state.settings.timeFormat)
        .asksBeforeLogging(model)
        .welcomes()
        .privacyShield(phase)
        .onReceive(NotificationCenter.default.publisher(for:.daylightShake)) { _ in
            model.shake()
        }
        .onReceive(NotificationCenter.default.publisher(for:UIApplication.significantTimeChangeNotification)) { _ in model.reload(); model.reminders.requestRefresh() }
        .onReceive(NotificationCenter.default.publisher(for:.NSSystemTimeZoneDidChange)) { _ in model.reminders.requestRefresh() }
        .task { await model.listen() }
        .task {
            // Warm the shared capture parser once after launch, so its first-use cost
            // isn't paid on the first keystroke in the capture sheet.
            try? await Task.sleep(for:.seconds(1))
            _ = model.parse("")
        }
        .task(id:phase) { if phase == .active { await model.health.refresh(model) } }
        .task { while !Task.isCancelled {
            do { try await Task.sleep(for:.seconds(30)) } catch { break }
            if phase == .active { model.reload(); model.pro.refresh() }
        }}
    }
}
/// Lets a page scroll until its end is clear of the bar.
private struct AboveBar: ViewModifier {
    @Environment(\.bottomBar) private var bar
    func body(content: Content) -> some View { content.safeAreaPadding(.bottom,bar) }
}
/// Remembers how far each tab was scrolled and returns to it when the tab opens again.
/// UIKit, because iOS 17 can only restore a SwiftUI scroll view to a row, not to a distance, and Inbox is a List.
private struct KeepsPlace: UIViewRepresentable {
    let tab: SectionTab
    let restart: Int
    let model: Planner
    func makeUIView(context: Context) -> Keeper {
        let view = Keeper()
        view.isUserInteractionEnabled = false
        view.restart = restart
        view.place = model.places[tab] ?? 0
        view.moved = { [weak model, tab] in model?.places[tab] = $0 }
        return view
    }
    func updateUIView(_ view: Keeper, context: Context) {
        guard view.restart != restart else { return }
        view.restart = restart
        view.goToTop()
    }

    final class Keeper: UIView {
        var restart = 0
        var place: CGFloat = 0
        var moved: (CGFloat) -> Void = { _ in }
        private weak var scroll: UIScrollView?
        private var watching = [NSKeyValueObservation]()
        private var returned = false
        override func didMoveToWindow() {
            super.didMoveToWindow()
            attachSoon()
        }
        override func layoutSubviews() {
            super.layoutSubviews()
            attachSoon()
        }
        /// One turn later: while tabs change, the screen being left is still here and would be found instead.
        private func attachSoon() {
            guard window != nil, scroll?.window == nil else { return }
            DispatchQueue.main.async { [weak self] in self?.attach() }
        }
        func goToTop() {
            guard let scroll else { return }
            returned = true // The top is asked for, so an old place that could not be reached no longer counts.
            scroll.setContentOffset(CGPoint(x: scroll.contentOffset.x, y: -scroll.adjustedContentInset.top), animated: true)
        }
        private func attach() {
            guard window != nil, scroll?.window == nil, let found = nearest() else { return }
            scroll = found
            watching = [
                found.observe(\.contentSize) { [weak self] _, _ in MainActor.assumeIsolated { self?.giveBack() } },
                found.observe(\.contentOffset) { [weak self] _, _ in MainActor.assumeIsolated { self?.remember() } }
            ]
            giveBack()
        }
        /// The screen's own scroll view: the outermost one next to this view.
        private func nearest() -> UIScrollView? {
            var parent = superview
            while let current = parent {
                var level = current.subviews
                while !level.isEmpty {
                    if let found = level.lazy.compactMap({ $0 as? UIScrollView }).first { return found }
                    level = level.flatMap(\.subviews)
                }
                parent = current is UIWindow ? nil : current.superview
            }
            return nil
        }
        /// Waits until the rows are laid out far enough to scroll there.
        private func giveBack() {
            guard !returned, let scroll, scroll.contentSize.height > 0, scroll.bounds.height > 0 else { return }
            let inset = scroll.adjustedContentInset
            let farthest = max(0, scroll.contentSize.height + inset.top + inset.bottom - scroll.bounds.height)
            let y = min(place, farthest)
            if place > 0 { scroll.contentOffset.y = y - inset.top }
            returned = y == place
        }
        private func remember() {
            guard let scroll, scroll.window != nil else { return }
            // A person who scrolls first wins over a place that no longer exists.
            if scroll.isTracking { returned = true }
            if returned { moved(max(0, scroll.contentOffset.y + scroll.adjustedContentInset.top)) }
        }
    }
}
extension View {
    func errorAlert(_ model: Planner, active: Bool) -> some View {
        alert("Daylight",isPresented:Binding(get:{ active && model.error != nil },set:{ if !$0 {model.error = nil} })) {
            Button("OK") { model.error = nil }
        } message: { Text(model.error ?? "") }
    }
}
struct HistoryButtons: View {
    @Environment(Planner.self) var model
    var body: some View {
        Button { model.undo() } label: { Label("Undo",systemImage:"arrow.uturn.backward") }.disabled(!model.state.canUndo)
        Button { model.redo() } label: { Label("Redo",systemImage:"arrow.uturn.forward") }.disabled(!model.state.canRedo)
    }
}
/// Reports a capture control's frame in the bottom bar; nil once it leaves the bar. Each control has its own entry:
/// when the phone unfolds, the one sliding away still reports after the new one has.
private struct Docking: ViewModifier {
    enum Place { case pill, beside, above }
    static let space = "BottomBar"
    let place: Place
    @Binding var docks: [Place: CGRect]
    func body(content: Content) -> some View {
        content.onGeometryChange(for: CGRect.self) { $0.frame(in: .named(Self.space)) } action: { docks[place] = $0 }
            .onDisappear { docks[place] = nil }
    }
}

/// What a save did, with Undo for that save and View for a task that isn't on screen.
struct MessageBar: View {
    @Environment(Planner.self) var model
    @Environment(\.dynamicTypeSize) private var textSize
    let message: Planner.Message
    var body: some View {
        let buttons = message.change != nil || message.task != nil || message.open != nil
        let layout = textSize.isAccessibilitySize && buttons
            ? AnyLayout(VStackLayout(alignment:.leading,spacing:4)) : AnyLayout(HStackLayout(spacing:8))
        layout {
            Text(message.text).font(.type(.bodyMd)).foregroundStyle(Color.toastText)
                .padding(.vertical,8).frame(maxWidth:.infinity,alignment:.leading)
            if buttons {
                HStack(spacing:4) {
                    if let task = message.task {
                        Button { model.view(task) } label: { Text("View").foregroundStyle(Color.toastText).padding(.horizontal,12).frame(minHeight:44).contentShape(Rectangle()) }
                    }
                    if let open = message.open {
                        Button { model.follow(open) } label: { Text(open.label).foregroundStyle(Color.toastText).padding(.horizontal,12).frame(minHeight:44).contentShape(Rectangle()) }
                    }
                    if message.change != nil {
                        Button { Task { await model.undoMessage() } } label: {
                            Text("Undo").foregroundStyle(.white).padding(.horizontal,14).frame(minHeight:38).background(Color.action,in:Capsule())
                                .frame(minHeight:44).contentShape(Rectangle())
                        }
                    }
                }.font(.type(.labelLg)).fixedSize()
            }
        }.padding(.leading,18).padding(.trailing,buttons ? 6 : 18).padding(.vertical,3)
            .background(Color.toast,in:RoundedRectangle(cornerRadius:25))
            .overlay(RoundedRectangle(cornerRadius:25).stroke(Color.toastOutline,lineWidth:1).allowsHitTesting(false))
            .padding(.horizontal,20).padding(.bottom,6)
    }
}

struct BottomBar: View {
    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(Planner.self) var model
    /// The bar stays above the keyboard, so the keyboard would lift it over the content
    /// (Search results). While Search's field has the keyboard up, the tabs step aside.
    @State private var keyboardUp = false
    /// The capture control's frame in this bar, so the resting Assistant orb can dock beside it.
    var dock: Binding<CGRect?> = .constant(nil)
    @State private var docks: [Docking.Place: CGRect] = [:]
    @AppStorage("assistant.orb.hidden") private var orbHidden = false
    @AppStorage("assistant.orb.x") private var orbX = 1.0
    @AppStorage("assistant.orb.y") private var orbY = 1.0
    /// Trailing room for a docked orb, so it never covers the pill, the mic or the rows above.
    var trailing: CGFloat {
        AssistantSurface.isDocked(x:orbX,y:orbY) && AssistantSurface.shows(model,hidden:orbHidden) ? AssistantSurface.dockInset : 20
    }
    var body: some View {
        VStack(spacing:0) {
            // New task shows what it adds itself, with its own Undo. Focus keeps its buttons where they are and shows it above them.
            if let message = model.message, !model.isCapturing, model.path.last != .focus { MessageBar(message:message) }
            if let session = model.session, model.path.isEmpty, !model.selecting, !hiddenForKeyboard {
                // Its room at the side is the one of the pill below, which the assistant's button can stand in.
                FocusBar(session:session).frame(maxWidth:wide ? 420 : .infinity).padding(.leading,20).padding(.trailing,trailing).padding(.top,8).padding(.bottom,wide ? 8 : 0)
            }
            if model.selecting { BatchBar() }
            else if showCapture && !wide && !hiddenForKeyboard { capturePill }
            if showTabs && !hiddenForKeyboard {
                Group {
                    if wide {
                        ViewThatFits(in:.horizontal) {
                            // Capture's room is kept on both sides, also without it, so the tabs are centred and never move.
                            HStack(spacing:12) {
                                captureButton.hidden()
                                tabs.frame(maxWidth:420).frame(maxWidth:.infinity)
                                if offersCapture { captureButton.modifier(Docking(place:.beside,docks:$docks)) } else { captureButton.hidden() }
                            }.padding(.horizontal,trailing)
                            VStack(spacing:0) {
                                if offersCapture { captureButton.modifier(Docking(place:.above,docks:$docks)).padding(.vertical,14).frame(maxWidth:.infinity,alignment:.trailing).padding(.trailing,trailing) }
                                tabs
                            }
                        }
                    } else { tabs }
                }.padding(.vertical,6).frame(maxWidth:.infinity).overlay(alignment:.top) { Divider() }
            }
        }.coordinateSpace(.named(Docking.space)).background(Color.paper)
        .onChange(of:wide ? docks[.beside] ?? docks[.above] : docks[.pill],initial:true) { dock.wrappedValue = $1 }
        .onReceive(NotificationCenter.default.publisher(for:UIResponder.keyboardWillShowNotification)) { _ in keyboardUp = true }
        .onReceive(NotificationCenter.default.publisher(for:UIResponder.keyboardWillHideNotification)) { _ in keyboardUp = false }
    }
    private var wide: Bool { sizeClass == .regular }
    private var offersCapture: Bool { showCapture && !model.selecting }
    private var captureButton: some View {
        Button { model.capture() } label: {
            Text("Capture").font(.bodyText(16,bold:true)).foregroundStyle(.white).lineLimit(1)
                .padding(.horizontal,24).frame(minHeight:50).background(Color.action,in:Capsule())
        }.fixedSize().accessibilityIdentifier("Capture")
    }
    private var capturePill: some View {
        HStack {
            Button { model.capture() } label: {
                Text("Capture…").frame(maxWidth:.infinity,minHeight:50,alignment:.leading).foregroundStyle(Color.muted).contentShape(Rectangle())
            }.accessibilityIdentifier("Capture")
            if model.speech.isAvailable {
                Button { model.capture(mic:true) } label: { Image(systemName:"mic").frame(width:44,height:48) }.foregroundStyle(Color.blueInk).accessibilityLabel("Dictate task")
            }
        }.padding(.leading,20).padding(.trailing,6).background(Color.sheet,in:Capsule())
            .overlay(Capsule().stroke(Color.line)).modifier(Docking(place:.pill,docks:$docks))
            .padding(.leading,20).padding(.trailing,trailing).padding(.vertical,10)
    }
    private var tabs: some View {
        HStack {
            ForEach(SectionTab.allCases,id:\.self) { tab in
                let active = model.tab == tab
                Button {
                    model.select(tab)
                } label: {
                    VStack(spacing:4) {
                        Image(systemName:tab == .track ? "chart.line.uptrend.xyaxis" : tab == .today ? "calendar" : tab == .inbox ? "tray" : tab == .plan ? "calendar.day.timeline.left" : "checklist").font(.system(size:18))
                        Text(tab.rawValue).font(.bodyText(11,bold:true)).lineLimit(1).minimumScaleFactor(0.4)
                    }.frame(minWidth:56,minHeight:48).background(active ? Color.wash : Color.clear,in:RoundedRectangle(cornerRadius:12))
                        .foregroundStyle(active ? Color.blueInk : Color.muted).frame(maxWidth:.infinity).contentShape(Rectangle())
                }.accessibilityIdentifier(tab.rawValue).accessibilityAddTraits(active ? .isSelected : [])
            }
        }
    }
    /// Only for Search's own field; a sheet's keyboard never moves this bar.
    var hiddenForKeyboard: Bool { keyboardUp && model.modal == nil && model.path.last == .search }
    var showCapture: Bool {
        if model.isArchived { return false }
        if case .folder(let id) = model.path.last { return model.state.folder(id)?.isPrivate != true || model.state.unlocked }
        return model.path.isEmpty
    }
    var showTabs: Bool {
        switch model.path.last {
        case .notifications, .healthAccess, .backup, .settings, .pro, .trash, .archive, .item, .capacity, .memory, .arrange, .template,
             .profile, .goals, .goal, .progress, .progressTasks, .smart, .smartFilter, .project, .ready, .focus: false
        default: true
        }
    }
}
