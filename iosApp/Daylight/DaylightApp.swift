import SwiftUI

@main struct DaylightApp: App {
    @UIApplicationDelegateAdaptor(DaylightDelegate.self) private var delegate
    @State private var model: Planner
    init() {
        let files = FileManager.default
        #if CHECKPOINT_PREVIEW && DEBUG && targetEnvironment(simulator)
        if CheckpointDemo.requested {
            // Every preview gets a fresh store outside the App Group, even after a failed import.
            let run = "\(CheckpointDemo.slug ?? "invalid")-\(UUID().uuidString)"
            let path = URL.applicationSupportDirectory.appending(path: "checkpoint-\(run).sqlite").path
            try? files.createDirectory(at: URL.applicationSupportDirectory, withIntermediateDirectories: true)
            let defaults = UserDefaults(suiteName: "Daylight.CheckpointPreview.\(run)")!
            let planner = Planner(path: path, pro: DaylightPro(defaults: defaults))
            _model = State(initialValue: planner)
            do {
                guard let slug = CheckpointDemo.slug else {
                    throw BackupReceipt.Failure(message: "Unknown checkpoint persona.")
                }
                guard CheckpointDemo.hasModel else {
                    throw BackupReceipt.Failure(message: "No checkpoint or local API key is installed.")
                }
                guard planner.error == nil, planner.state.tasks.isEmpty,
                      planner.state.lists.isEmpty, planner.state.tracking.trackers.isEmpty else {
                    throw BackupReceipt.Failure(message: "The demo needs an empty store.")
                }
                if slug != "empty" {
                    let world = URL.documentsDirectory.appending(path: "\(slug)-public.daylight")
                    let data = try Data(contentsOf: world).base64EncodedString()
                    let info = try BackupReceipt.read(planner.store.inspectBackup(data: data))
                    guard info.includesPrivate == false else {
                        throw BackupReceipt.Failure(message: "The checkpoint preview needs a public world.")
                    }
                    _ = try BackupReceipt.read(planner.store.restoreBackup(data: data, confirmed: true))
                    planner.reload()
                    guard planner.error == nil, !planner.state.tasks.isEmpty,
                          !planner.state.lists.contains(where: \.isPrivate),
                          !planner.state.tracking.trackers.contains(where: \.isPrivate) else {
                        throw BackupReceipt.Failure(message: "The public checkpoint world is unavailable.")
                    }
                }
                planner.usesCheckpoint = true
                planner.pro.activate(.monthly)
                UserDefaults.standard.set(false, forKey: "assistant.orb.hidden")
                CheckpointDemo.stream("Loaded \(slug)")
            } catch {
                planner.error = error.localizedDescription
                CheckpointDemo.stream("Stopped · \(error.localizedDescription)")
            }
            // Fixture alerts, Spotlight results and widgets stay disconnected.
            return
        }
        #endif
        let group = Bundle.main.object(forInfoDictionaryKey: "DaylightGroup") as? String
        let folder = group.flatMap { files.containerURL(forSecurityApplicationGroupIdentifier:$0) } ??
            files.urls(for:.applicationSupportDirectory,in:.userDomainMask)[0]
        try? files.createDirectory(at:folder,withIntermediateDirectories:true,
                                   attributes:[.protectionKey:FileProtectionType.completeUntilFirstUserAuthentication])
        let name = ProcessInfo.processInfo.arguments.contains("-ui-testing") ? "ui-\(UUID()).sqlite" : "Daylight.sqlite"
        let planner = Planner(path:folder.appending(path:name).path)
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
                    case .trash: TrashScreen()
                    case .archive: ArchiveScreen()
                    case .tracker(let id): TrackDetail(id:id)
                    case .trackExcuses(let id): TrackExcuses(id:id)
                    case .templates: TemplatesScreen()
                    case .search: SearchScreen()
                    case .tags: TagsScreen()
                    }
                }.background(Color.paper.ignoresSafeArea()).toolbar(.hidden,for:.navigationBar)
            }
            .background(Color.paper.ignoresSafeArea())
        }
        .statusBarBackdrop()
        .safeAreaInset(edge:.bottom, spacing:0) {
            BottomBar(dock: $captureDock).onGeometryChange(for: CGFloat.self) { $0.size.height } action: { barHeight = $0 }
        }
        .modifier(AssistantSurface(barHeight: barHeight, dock: captureDock))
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
                case .trackEdit(let t): TrackEdit(original:t)
                case .trackLog(let config): TrackLog(context:config)
                default: ActionSheetContent(modal:modal)
                }
            }.font(.bodyText()).foregroundStyle(Color.ink).tint(.blueInk)
                .presentationBackground(Color.paper).presentationDragIndicator(.visible)
                .privacyShield(phase).errorAlert(model,active:true)
        }
        .sheet(isPresented: Binding(get: { model.modal == nil && model.reminders.explain }, set: { value in
            if !value && model.reminders.explain { model.reminders.permissionChoice(false) }
        })) { NotificationPrimer().privacyShield(phase) }
        .errorAlert(model,active:model.modal == nil)
        .confirmationDialog("Complete all unfinished steps?",isPresented:Binding(get:{ !model.toConfirm.isEmpty }, set:{ if !$0 { model.toConfirm = [] } }),titleVisibility:.visible, presenting:model.toConfirm) { ids in
            Button("Complete all") { model.toggle(ids,complete:true,confirmed:true,occurrence:model.confirmationOccurrence) }
            Button("Cancel",role:.cancel) {}
        } message: { _ in Text("Every unfinished step will be marked done. You can undo this.") }
        .overlay { if let action = model.blockedAction { BlockedDialog(action:action) } }
        .onChange(of:model.path) { model.deselect() }
        .onChange(of:model.lock.isUnlocked) { model.syncPrivacy() }
        .onChange(of:phase,initial:true) {
            model.lock.sceneChanged(phase,delaySeconds:model.state.settings.lockDelay)
            if phase == .active { model.reload(); model.reminders.requestRefresh(); model.updateSurfaces(); model.pendingRoutes() }
        }
        .modifier(SystemActions())
        .privacyShield(phase)
        .onReceive(NotificationCenter.default.publisher(for:.daylightShake)) { _ in
            if model.state.canUndo && model.modal == nil { model.send("undo") }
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
        Button { model.send("undo") } label: { Label("Undo",systemImage:"arrow.uturn.backward") }.disabled(!model.state.canUndo)
        Button { model.send("redo") } label: { Label("Redo",systemImage:"arrow.uturn.forward") }.disabled(!model.state.canRedo)
    }
}
/// Reports the capture control's frame in the bottom bar; nil once it leaves the bar.
private struct Docking: ViewModifier {
    static let space = "BottomBar"
    @Binding var dock: CGRect?
    func body(content: Content) -> some View {
        content.onGeometryChange(for: CGRect.self) { $0.frame(in: .named(Self.space)) } action: { dock = $0 }
            .onDisappear { dock = nil }
    }
}

struct BottomBar: View {
    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(Planner.self) var model
    /// The bar sits in the root's bottom safe-area inset, so the keyboard would lift it over the content
    /// (Search results). While Search's field has the keyboard up, the tabs step aside.
    @State private var keyboardUp = false
    /// The capture control's frame in this bar, so the resting Assistant orb can dock beside it.
    var dock: Binding<CGRect?> = .constant(nil)
    @AppStorage("assistant.orb.hidden") private var orbHidden = false
    @AppStorage("assistant.orb.x") private var orbX = 1.0
    @AppStorage("assistant.orb.y") private var orbY = 1.0
    /// Trailing room for a docked orb, so it never covers the pill, the mic or the rows above.
    var trailing: CGFloat {
        AssistantSurface.isDocked(x:orbX,y:orbY) && AssistantSurface.shows(model,hidden:orbHidden) ? AssistantSurface.dockInset : 20
    }
    var body: some View {
        VStack(spacing:0) {
            if let toast = model.toast, model.state.canUndo {
                HStack { Text(toast).font(.type(.bodyMd)).foregroundStyle(Color.toastText).lineLimit(1); Spacer()
                    Button("Undo") { model.send("undo") }.font(.type(.labelLg)).foregroundStyle(.white).padding(.horizontal,14).frame(minHeight:38).background(Color.action,in:Capsule())
                }.padding(.leading,18).padding(.trailing,6).padding(.vertical,6)
                    .background(Color.toast,in:Capsule())
                    .overlay(Capsule().stroke(Color.toastOutline,lineWidth:1).allowsHitTesting(false))
                    .padding(.horizontal,20).padding(.bottom,6)
            }
            if model.selecting { BatchBar() }
            else if hiddenForKeyboard {}
            else if showCapture && sizeClass == .regular {
                HStack {
                    Spacer()
                    Button { model.capture() } label: {
                        Label("Capture",systemImage:"plus").font(.bodyText(16,bold:true)).foregroundStyle(.white)
                            .padding(.horizontal,24).frame(minHeight:50).background(Color.action,in:Capsule())
                    }.accessibilityIdentifier("Capture").modifier(Docking(dock:dock))
                }.padding(.leading,20).padding(.trailing,trailing).padding(.vertical,14)
            }
            else if showCapture {
                HStack {
                    Button { model.capture() } label: {
                        Text("Capture…").frame(maxWidth:.infinity,minHeight:50,alignment:.leading).foregroundStyle(Color.muted).contentShape(Rectangle())
                    }.accessibilityIdentifier("Capture")
                    if model.speech.isAvailable {
                        Button { model.capture(mic:true) } label: { Image(systemName:"mic").frame(width:44,height:48) }.foregroundStyle(Color.blueInk).accessibilityLabel("Dictate task")
                    }
                }.padding(.leading,20).padding(.trailing,6).background(Color.sheet,in:Capsule())
                    .overlay(Capsule().stroke(Color.line)).modifier(Docking(dock:dock))
                    .padding(.leading,20).padding(.trailing,trailing).padding(.vertical,10)
            }
            if showTabs && !hiddenForKeyboard {
                HStack {
                    ForEach(SectionTab.allCases,id:\.self) { tab in
                        let active = model.tab == tab
                        Button {
                            model.path = []; model.tab = tab; model.deselect()
                        } label: {
                            VStack(spacing:4) {
                                Image(systemName:tab == .track ? "chart.line.uptrend.xyaxis" : tab == .today ? "calendar" : tab == .inbox ? "tray" : tab == .plan ? "calendar.day.timeline.left" : "checklist").font(.system(size:18))
                                Text(tab.rawValue).font(.bodyText(11,bold:true))
                            }.frame(minWidth:56,minHeight:48).background(active ? Color.wash : Color.clear,in:RoundedRectangle(cornerRadius:12))
                                .foregroundStyle(active ? Color.blueInk : Color.muted).frame(maxWidth:.infinity).contentShape(Rectangle())
                        }.accessibilityIdentifier(tab.rawValue).accessibilityAddTraits(active ? .isSelected : [])
                    }
                }.frame(maxWidth:sizeClass == .regular ? 420 : .infinity).padding(.vertical,6).frame(maxWidth:.infinity).overlay(alignment:.top) { Divider() }
            }
        }.coordinateSpace(.named(Docking.space)).background(Color.paper)
        .onReceive(NotificationCenter.default.publisher(for:UIResponder.keyboardWillShowNotification)) { _ in keyboardUp = true }
        .onReceive(NotificationCenter.default.publisher(for:UIResponder.keyboardWillHideNotification)) { _ in keyboardUp = false }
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
        case .notifications, .healthAccess, .backup, .settings, .pro, .trash, .archive, .item, .capacity, .memory: false
        default: true
        }
    }
}

#if CHECKPOINT_PREVIEW && DEBUG && targetEnvironment(simulator)
@MainActor enum CheckpointDemo {
    private static let arguments = ProcessInfo.processInfo.arguments
    static let slug: String? = {
        guard let flag = arguments.firstIndex(of: "-persona") else { return "grad-student" }
        let allowed = ["empty", "bakery-owner", "college-student", "freelance-designer",
                       "grad-student", "retiree", "working-parent"]
        guard let value = arguments.dropFirst(flag + 1).first, allowed.contains(value) else { return nil }
        return value
    }()
    static let hasModel = FileManager.default.isReadableFile(
        atPath: URL.documentsDirectory.appending(path: "model.gguf").path) || FileManager.default.fileExists(
        atPath: URL.documentsDirectory.appending(path: "preview-api.key").path)
    static let requested = arguments.contains("-persona") || arguments.contains("-daylight-checkpoint-demo")
        || (hasModel && FileManager.default.isReadableFile(
            atPath: URL.documentsDirectory.appending(path: "grad-student-public.daylight").path))
    static var started = false
    static var pending: Bool {
        guard #available(iOS 27.3, *) else { return false }
        return !started && arguments.contains("-ui-testing") && arguments.contains("-daylight-checkpoint-demo")
    }

    static func stream(_ message: String) {
        FileHandle.standardOutput.write(Data("[CheckpointDemo] \(message)\n".utf8))
    }

    static func prompts() throws -> [String] {
        guard let slug else { throw BackupReceipt.Failure(message: "Unknown checkpoint persona.") }
        let source = URL.documentsDirectory.appending(path: "\(slug)-prompts.json")
        let prompts = try JSONDecoder().decode([String].self, from: Data(contentsOf: source))
        guard !prompts.isEmpty, prompts.allSatisfy({ !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }) else {
            throw BackupReceipt.Failure(message: "Expected nonempty checkpoint prompts.")
        }
        return prompts
    }
}
#endif
