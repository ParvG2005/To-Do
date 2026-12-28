import ActivityKit
import AppIntents
import Foundation
import class DaylightShared.DaylightStore
@preconcurrency import UserNotifications
import WidgetKit

/// The Focus session of this phone as it stood when it was read. Times are milliseconds. A running stopwatch counts from
/// `countFrom`, a timer to `endsAt`, so nothing here ever counts by itself. `length` is nil for a stopwatch.
struct FocusSession: Codable, Hashable, Sendable {
    let id, state: String
    let locked: Bool
    var taskId, occurrenceId, blockId, title: String?
    let done: Bool
    var length: Int64?
    let elapsed: Int64
    var left: Int64?
    let startedAt: Int64
    var countFrom, endsAt: Int64?

    var isOver: Bool { state == "over" }
    var isRunning: Bool { state == "running" }
    static func date(_ ms: Int64) -> Date { Date(timeIntervalSince1970: Double(ms) / 1000) }
    static func read(_ store: DaylightStore) -> FocusSession? {
        struct Reply: Decodable { var session: FocusSession? }
        return (try? JSONDecoder().decode(Reply.self, from: Data(store.focusSession().utf8)))?.session
    }
}
/// "6:05", "1:02:05".
func clockText(_ ms: Int64) -> String {
    let s = max(0, ms) / 1000
    func two(_ n: Int64) -> String { n < 10 ? "0\(n)" : "\(n)" }
    return s >= 3600 ? "\(s / 3600):\(two(s / 60 % 60)):\(two(s % 60))" : "\(s / 60):\(two(s % 60))"
}

/// What the Live Activity draws. The system runs the clock between the two moments, so it is only sent when something changed.
struct FocusAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        /// Never there for Private work: the Lock Screen can be read by anyone.
        var title: String?
        let state: String
        var from, end: Date?
        /// The clock while nothing runs.
        let face: String
        let timer: Bool
        let measured: Int
        init(_ session: FocusSession) {
            title = session.locked ? nil : session.title
            state = session.state
            from = session.isRunning ? session.countFrom.map(FocusSession.date) : nil
            end = session.isRunning ? session.endsAt.map(FocusSession.date) : nil
            face = clockText(session.length.map { $0 - session.elapsed + 999 } ?? session.elapsed)
            timer = session.length != nil
            measured = Int(session.elapsed / 60_000)
        }
    }
    let session: String
}

/// The alert at the end of a timer.
enum FocusAlert {
    static let id = "focus.end", category = "dl.focus", key = "focus"
    /// iOS keeps 64 requests and drops the last ones without a word. Task reminders come first.
    static func fits(beside reminders: Int) -> Bool { reminders < 64 }
    static func request(_ session: FocusSession, now: Date, sensitive: Bool) -> UNNotificationRequest? {
        guard session.isRunning, let length = session.length, let end = session.endsAt else { return nil }
        let content = UNMutableNotificationContent()
        content.title = "Time is up"
        let minutes = Int(length / 60_000)
        let measured = (minutes >= 60 ? "\(minutes / 60)h" + (minutes % 60 > 0 ? " \(minutes % 60)m" : "") : "\(minutes)m") + " measured"
        content.body = [session.locked ? nil : session.title, measured].compactMap(\.self).joined(separator: " · ")
        content.categoryIdentifier = category
        content.userInfo = [key: session.id]
        content.sound = .default
        content.interruptionLevel = sensitive ? .timeSensitive : .active
        // By the time that goes by, as the session counts: a changed clock moves nothing.
        return UNNotificationRequest(identifier: id, content: content,
            trigger: UNTimeIntervalNotificationTrigger(timeInterval: max(1, FocusSession.date(end).timeIntervalSince(now)), repeats: false))
    }
}

/// The Focus session outside the app: a Live Activity while there is one, and an alert when a timer reaches its end.
/// Both are made from the session as it is saved, so they can be put right at any moment.
@MainActor
enum FocusSurface {
    /// What the button of a timer adds, in minutes.
    nonisolated static let more: Int32 = 5
    /// Off in tests, which share the phone's notifications with the real app.
    static var isOn = false
    /// A button outside the app was used. With an answer: the session was finished, and this is what was saved.
    static var changed: ((String?) -> Void)?
    /// How many task reminders the phone holds.
    static var reminders = 0
    private static var worker: Task<Void, Never>?
    private static var requested = false

    static func refresh() async {
        guard isOn else { return }
        requested = true
        if let worker { await worker.value; return }
        let job = Task { @MainActor in
            while requested {
                requested = false
                await update()
            }
            worker = nil
        }
        worker = job
        await job.value
    }
    private static func update() async {
        let session: FocusSession?
        // The locked library, as for the widgets: it can't name Private work. One that can't be read says nothing about
        // the session, but one without a session takes both away.
        do { session = try SurfaceBridge.focus { FocusSession.read($0) } } catch { return }
        // The library doesn't report a session, so nothing else tells the widget.
        WidgetCenter.shared.reloadTimelines(ofKind: NowNext.kind)
        await show(session)
        await alert(session)
    }
    private nonisolated static func show(_ session: FocusSession?) async {
        for activity in Activity<FocusAttributes>.activities where activity.attributes.session != session?.id {
            await activity.end(nil, dismissalPolicy: .immediate)
        }
        guard let session else { return }
        let state = FocusAttributes.ContentState(session)
        // At its end the system draws it again by itself, and it says that the time is up.
        let content = ActivityContent(state: state, staleDate: state.end)
        if let open = Activity<FocusAttributes>.activities.first(where: { $0.activityState == .active || $0.activityState == .stale }) {
            if open.content.state != state { await open.update(content) }
        } else if ActivityAuthorizationInfo().areActivitiesEnabled {
            // Refused while the app is in the background; the next visit to the app tries again.
            _ = try? Activity.request(attributes: FocusAttributes(session: session.id), content: content)
        }
    }
    private static func alert(_ session: FocusSession?) async {
        let center = UNUserNotificationCenter.current()
        if session?.isOver != true { center.removeDeliveredNotifications(withIdentifiers: [FocusAlert.id]) }
        let settings = await center.notificationSettings()
        guard let session, FocusAlert.fits(beside: reminders),
              let request = FocusAlert.request(session, now: .now, sensitive: settings.timeSensitiveSetting == .enabled) else {
            center.removePendingNotificationRequests(withIdentifiers: [FocusAlert.id])
            return
        }
        try? await center.add(request)
    }

    /// One button of the Live Activity or of the alert. One that belongs to an older session does nothing.
    static func act(_ action: String, on id: String) async {
        let finished: String? = try? SurfaceBridge.focus { store in
            guard FocusSession.read(store)?.id == id else { return nil }
            switch action {
            case "pause": _ = store.pauseFocus()
            case "resume": _ = store.resumeFocus()
            case "more": _ = store.extendFocus(minutes: more)
            case "finish": return store.finishFocus(id: id)
            default: break
            }
            return nil
        }
        await refresh()
        if finished != nil { await SurfaceBridge.didMutate?() }
        changed?(finished)
    }
    /// What was tapped on the alert.
    static func answer(_ action: String, _ id: String) async {
        if action == UNNotificationDefaultActionIdentifier { SurfaceBridge.route("focus") }
        else if action != UNNotificationDismissActionIdentifier { await act(action, on: id) }
    }
}

/// A button of the Live Activity. The system runs it in the app, which it starts for this when it is closed.
struct FocusButton: LiveActivityIntent {
    static let title: LocalizedStringResource = "Change the Focus session"
    static let isDiscoverable = false
    @Parameter(title: "Action") var action: String
    @Parameter(title: "Session") var session: String
    init() {}
    init(_ action: String, _ session: String) {
        self.action = action
        self.session = session
    }
    func perform() async throws -> some IntentResult {
        await FocusSurface.act(action, on: session)
        return .result()
    }
}
