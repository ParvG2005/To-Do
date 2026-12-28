import SwiftUI
import AppIntents
import CoreSpotlight
import WidgetKit

struct SearchRecord: Equatable, Sendable {
    let identifier, title: String
    static func publicItems(_ library: LibraryState) -> [Self] {
        let folders = library.folders.filter { !$0.isPrivate }
        let allowed = Set(folders.map(\.id))
        return folders.map { Self(identifier:"list/\($0.id)",title:$0.name) } +
            library.tasks.compactMap { item in
                guard item.deletedAt == nil, item.listId.map(allowed.contains) ?? true else { return nil }
                return Self(identifier:"task/\(item.id)",title:item.title)
            }
    }
}

@MainActor final class SearchPublisher {
    private var next: [SearchRecord]?
    private var previous: [String:String]?
    private var running = false
    private let domain = "daylight.organizer"

    func publish(_ records: [SearchRecord]) {
        next = records
        guard !running, CSSearchableIndex.isIndexingAvailable() else { return }
        running = true
        Task {
            defer { running = false }
            let index = CSSearchableIndex.default()
            while let records = next {
                next = nil
                let values = Dictionary(records.map { ($0.identifier,$0.title) }, uniquingKeysWith: { _,new in new })
                if previous == values { continue }
                do {
                    if let previous {
                        let stale = previous.keys.filter { values[$0] == nil }
                        if !stale.isEmpty { try await index.deleteSearchableItems(withIdentifiers:stale) }
                    } else {
                        try await index.deleteSearchableItems(withDomainIdentifiers:[domain])
                    }
                    let newItems = records.compactMap { item -> CSSearchableItem? in
                        guard previous?[item.identifier] != item.title else { return nil }
                        let attrs = CSSearchableItemAttributeSet(contentType:.item)
                        attrs.title = item.title
                        let result = CSSearchableItem(uniqueIdentifier:item.identifier,domainIdentifier:domain,attributeSet:attrs)
                        result.expirationDate = .distantFuture
                        return result
                    }
                    if !newItems.isEmpty { try await index.indexSearchableItems(newItems) }
                    previous = values
                } catch {
                    // Retry a full index rebuild on the next change or foreground entry.
                    previous = nil
                }
            }
        }
    }
}

@MainActor final class DaylightDelegate: NSObject, UIApplicationDelegate {
    func application(_ application:UIApplication, configurationForConnecting session:UISceneSession,
                     options:UIScene.ConnectionOptions) -> UISceneConfiguration {
        if let shortcut = options.shortcutItem { ShortcutEvents.accept(shortcut) }
        Arrival.read(options)
        let scene = UISceneConfiguration(name:nil,sessionRole:session.role)
        scene.delegateClass = ShortcutEvents.self
        return scene
    }
}
@MainActor final class ShortcutEvents: NSObject, UIWindowSceneDelegate {
    static var pending: URL?
    static func accept(_ item:UIApplicationShortcutItem) {
        guard let action = ["today","capture","search"].first(where:{ item.type == "daylight." + $0 }),
              let url = URL(string:"daylight://" + action) else { return }
        pending = url
        NotificationCenter.default.post(name:.shortcutReady,object:nil)
    }
    func windowScene(_ windowScene:UIWindowScene,performActionFor shortcutItem:UIApplicationShortcutItem,
                     completionHandler:@escaping (Bool)->Void) {
        Self.accept(shortcutItem)
        completionHandler(true)
    }
}
extension Notification.Name { static let shortcutReady = Notification.Name("Daylight.shortcutReady") }

extension Planner {
    func updateSurfaces() {
        guard publishesSystemData else { return }
        searchPublisher.publish(SearchRecord.publicItems(state))
        DaylightShortcuts.updateAppShortcutParameters()
        WidgetCenter.shared.reloadAllTimelines()
    }
    func pendingRoutes() {
        if let url = ShortcutEvents.pending { ShortcutEvents.pending = nil; openSurface(url) }
        if let url = SurfaceBridge.takeRoute() { openSurface(url) }
    }
    func openSurface(_ url:URL) {
        guard url.scheme == "daylight", let action = url.host else { return }
        let value = url.lastPathComponent
        reload()
        switch action {
        case "today","capture","search","focus": break
        case "list","task":
            guard SearchRecord.publicItems(state).contains(where:{ $0.identifier == action + "/" + value }) else { return }
        case "log":
            guard let tracker = state.tracking.item(value), tracker.active, !tracker.isPrivate else { return }
        default: return
        }
        visit()
        let sheet: Modal? = action == "capture" ? .capture(nil,nil,false) :
            action == "log" ? state.tracking.item(value).map { .trackLog(LogContext(tracker:$0)) } : nil
        leaveDraft(for:sheet) { [self] in
            modal = nil
            path = []
            deselect()
            switch action {
            case "today": tab = .today
            // A running Focus session is about a task. Without one there is Today.
            case "focus": tab = .today; path = focusTask.map { [.item($0)] } ?? []
            case "capture": capture()
            case "search": tab = .inbox; path = [.search]
            case "task": path = [.item(value)]
            case "list": tab = .lists; path = [.folder(value)]
            case "log":
                tab = .track
                if let tracker = state.tracking.item(value) { trackLog(tracker) }
            default: break
            }
        }
    }
    /// The task of the running Focus session, unless it is locked.
    private var focusTask: String? {
        struct Reply: Decodable { struct Session: Decodable { var taskId: String? }; var session: Session? }
        return (try? JSONDecoder().decode(Reply.self,from:Data(store.focusSession().utf8)))?.session?.taskId.flatMap { state.item($0)?.id }
    }
    /// Runs `action`, which replaces the open sheet with `sheet`. Unsaved changes are only dropped after asking.
    /// A UIKit alert, because the sheet can have a sheet of its own on top and this has to show above both.
    func leaveDraft(for sheet:Modal? = nil, _ action:@escaping () -> Void) {
        if drafts.isEmpty { action(); return }
        if let sheet, sheet.id == modal?.id { return }
        guard var top = UIApplication.shared.connectedScenes.compactMap({ ($0 as? UIWindowScene)?.keyWindow }).first?.rootViewController else { return }
        while let next = top.presentedViewController, !next.isBeingDismissed { top = next }
        let alert = UIAlertController(title:"Discard your changes?",message:"Opening this closes what you’re editing.",preferredStyle:.alert)
        alert.addAction(UIAlertAction(title:"Keep editing",style:.cancel))
        alert.addAction(UIAlertAction(title:"Discard",style:.destructive) { [self] _ in
            if isCapturing { creating?.discard() }
            action()
        })
        top.present(alert,animated:true)
    }
    /// Sends a command and, when it needs Private open, unlocks and tries once more. False with no `error`: unlocking was canceled.
    @discardableResult
    func sendUnlocking(_ op:String, _ fields:[String:Any] = [:], toast:String? = nil) async -> Bool {
        if send(op,fields,toast:toast) { return true }
        guard error == "Unlock Private first" else { return false }
        error = nil
        guard await unlock() else { error = lock.message; return false }
        return send(op,fields,toast:toast)
    }
    func undo() { Task { if await sendUnlocking("undo") { show(Message(text:"Undone")) } } }
    func redo() { Task { await sendUnlocking("redo") } }

    func keyboardComplete() {
        guard !isArchived, modal == nil else { return }
        var ids = Array(selected)
        if ids.isEmpty, case .item(let id) = path.last { ids = [id] }
        let available = Set(state.visible.filter { !$0.done }.map(\.id))
        ids = ids.filter(available.contains)
        if !ids.isEmpty { toggle(ids,complete:true) }
    }
}

private struct DraftGuard: ViewModifier {
    @Environment(Planner.self) private var model
    @State private var id = UUID()
    let changed, isPrivate, pushed: Bool
    func body(content:Content) -> some View {
        content.interactiveDismissDisabled(changed)
            .onChange(of:changed ? isPrivate : nil as Bool?,initial:true) { model.drafts[id] = $1 }
            .onDisappear { if !pushed { model.drafts[id] = nil } }
    }
}
extension View {
    /// Keeps unsaved changes: swiping down does nothing, links and notifications ask first, and relocking
    /// Private closes the sheet only when `isPrivate`. `pushed` is for a form that other screens can cover.
    func draft(_ changed:Bool, isPrivate:Bool, pushed:Bool = false) -> some View {
        modifier(DraftGuard(changed:changed,isPrivate:isPrivate,pushed:pushed))
    }
}

struct KeyboardActions: View {
    @Environment(Planner.self) var model
    var body: some View {
        Group {
            Button("Open Quick capture") { model.capture() }.keyboardShortcut("n")
            Button("Find tasks") { if model.path.last != .search { model.path.append(.search) } }.keyboardShortcut("f")
            if model.selecting { TaskKeyResponder { model.keyboardComplete() } }
            Button("Undo last change") { model.undo() }.keyboardShortcut("z").disabled(!model.state.canUndo)
            Button("Redo last change") { model.redo() }.keyboardShortcut("z",modifiers:[.command,.shift]).disabled(!model.state.canRedo)
            ForEach(Array(SectionTab.allCases.enumerated()),id:\.offset) { index, tab in
                Button("Switch to " + tab.rawValue) { model.select(tab) }
                    .keyboardShortcut(KeyEquivalent(Character(String(index+1))))
            }
        }
        .disabled(model.modal != nil || model.welcoming || !model.toConfirm.isEmpty || model.finishing != nil || model.askingUndo || model.blockedAction != nil)
        .accessibilityHidden(true).opacity(0).frame(width:0,height:0).clipped().allowsHitTesting(false)
    }
}

struct SystemActions: ViewModifier {
    @Environment(Planner.self) private var model
    func body(content:Content) -> some View {
        content.background { KeyboardActions() }
            .onOpenURL { model.openSurface($0) }
            .onContinueUserActivity(CSSearchableItemActionType) { activity in
                if let id = activity.userInfo?[CSSearchableItemActivityIdentifier] as? String,
                   let url = URL(string:"daylight://" + id) { model.openSurface(url) }
            }
            .onReceive(NotificationCenter.default.publisher(for:.shortcutReady)) { _ in model.pendingRoutes() }
    }
}

/// A focused responder lets the open task receive Return even after a capture
/// sheet's text field has resigned. Editing controls take precedence while open.
struct TaskKeyResponder: UIViewRepresentable {
    let complete: () -> Void
    func makeUIView(context:Context) -> TaskKeyView { TaskKeyView() }
    func updateUIView(_ view:TaskKeyView,context:Context) { view.complete = complete }

    final class TaskKeyView: UIView {
        var complete: (() -> Void)?
        override var canBecomeFirstResponder: Bool { true }
        override func didMoveToWindow() {
            super.didMoveToWindow()
            if window != nil { becomeFirstResponder() }
        }
        override var keyCommands: [UIKeyCommand]? {
            let command = UIKeyCommand(title:"Complete task",action:#selector(finish),input:"\r",modifierFlags:.command)
            command.wantsPriorityOverSystemBehavior = true
            return [command]
        }
        @objc private func finish() { complete?() }
        override func pressesBegan(_ presses:Set<UIPress>,with event:UIPressesEvent?) {
            for press in presses {
                if let key = press.key, key.modifierFlags.contains(.command),
                   key.keyCode == .keyboardReturnOrEnter || key.keyCode == .keypadEnter || key.characters == "\r" || key.characters == "\n" {
                    complete?()
                    return
                }
            }
            super.pressesBegan(presses,with:event)
        }
    }
}
