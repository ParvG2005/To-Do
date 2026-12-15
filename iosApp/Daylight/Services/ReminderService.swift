import SwiftUI
import DaylightShared
@preconcurrency import UserNotifications
@preconcurrency import BackgroundTasks

struct TaskReminder: Codable, Identifiable, Equatable {
    var id = "", anchor = "none"
    var blockId: String?
    var offsetMin = 0, daysBefore = 0
    var time: String?
    var epochMillis: Int64?
    var zone: String?
    var kind = "normal"

    var label: String {
        if kind == "ready-to-start" { return "Ready to start" }
        if let epochMillis {
            let date = Date(timeIntervalSince1970: Double(epochMillis) / 1000)
            return date.formatted(date: .abbreviated, time: .shortened)
        }
        if daysBefore != 0 {
            let days = daysBefore == 1 ? "1 day before" : "\(daysBefore) days before"
            return days + (time.map { " · " + $0.reminderTime } ?? "")
        }
        if let time { return "On the day · " + time.reminderTime }
        let target = anchor == "deadline" ? "deadline" : anchor == "block" ? "block start" : "occurrence start"
        if offsetMin == 0 { return "At " + target }
        return "\(abs(offsetMin).reminderInterval) \(offsetMin < 0 ? "before" : "after") " + target
    }
}
extension Int {
    var reminderInterval: String { self % 60 == 0 ? (self == 60 ? "1 hour" : "\(self / 60) hours") : "\(self) min" }
}
extension String {
    var reminderTime: String {
        guard let date = Dates.format("HH:mm").date(from: self) else { return self }
        return Dates.format(hasSuffix(":00") ? "h a" : "h:mm a").string(from: date)
    }
}
struct DefaultReminders: Codable {
    var timedMin: Int? = 0, dateTime: String? = "09:00", blockMin: Int? = 0, allDayTime: String? = "09:00"
    var urgent = true, quiet = false, quietFrom = "22:00", quietTo = "07:00", banner = true
    var command: [String: Any] {
        var result = payload
        for key in ["timedMin", "dateTime", "blockMin", "allDayTime"] where result[key] == nil {
            result[key] = NSNull()
        }
        return result
    }
}
struct DeviceReminder: Codable, Sendable {
    let ownerId, occurrenceId, alertId, title, category: String
    let fireAt: Int64
    let isPrivate, urgent, ready, silent, snoozed: Bool
    var key: String { "dl:\(occurrenceId)/\(alertId)" }
    var date: Date { Date(timeIntervalSince1970: Double(fireAt) / 1000) }

    func request(timeSensitive: Bool) throws -> UNNotificationRequest {
        let content = UNMutableNotificationContent()
        content.title = isPrivate ? "Daylight reminder" : title
        content.categoryIdentifier = category == "task" ? (isPrivate ? "dl.private" : "dl.task") :
            (isPrivate || category == "log" ? "dl.log" : "dl.quickLog")
        content.userInfo = ["delivery": String(decoding: try JSONEncoder().encode(self), as: UTF8.self)]
        content.interruptionLevel = urgent && timeSensitive ? .timeSensitive : silent ? .passive : .active
        if !silent { content.sound = .default }
        var calendar = Calendar(identifier: .gregorian)
        // Pin to the intended instant. Floating routines are recomputed when the zone changes.
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        let parts = calendar.dateComponents([.calendar, .timeZone, .year, .month, .day, .hour, .minute, .second], from: date)
        return UNNotificationRequest(identifier: key, content: content,
            trigger: ready ? nil : UNCalendarNotificationTrigger(dateMatching: parts, repeats: false))
    }
}

struct ReminderReport: Decodable {
    var revision: Int64 = 0
    var remove: [String] = []
    var add: [DeviceReminder] = []
    var scheduled = 0, reserved = 0
    var coverage: String?
    var beyond: [String: [String]] = [:]
    var banner = true, hasAlerts = false
    var coverageLabel: String? {
        guard let day = coverage.flatMap({ Dates.format("yyyy-MM-dd").date(from: $0) }) else { return nil }
        return "Alerts scheduled through " + Dates.format("EEE d MMM").string(from: day)
    }
}

@MainActor @Observable final class ReminderService: NSObject, UNUserNotificationCenterDelegate {
    @ObservationIgnored private weak var model: Planner?
    @ObservationIgnored private var engine: AlertScheduler?
    @ObservationIgnored private var running: _Concurrency.Task<Void, Never>?
    @ObservationIgnored private var requested = false
    @ObservationIgnored private var defaults = UserDefaults.standard
    @ObservationIgnored private var center: UNUserNotificationCenter { .current() }
    private static let identifier = "com.daylight.alerts.refresh"
    private static let explainedKey = "Daylight.explainedNotifications"
    var report = ReminderReport()
    var permission: UNAuthorizationStatus = .notDetermined
    var timeSensitive = false
    var explain = false
    var failed = Set<String>()
    var unavailable: Bool { permission == .denied || permission == .notDetermined }
    var status: String { permission == .denied ? "Not allowed" : permission == .notDetermined ? "Off" : "Allowed" }

    func connect(_ model: Planner) {
        guard !ProcessInfo.processInfo.arguments.contains("-ui-testing"),
              ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] == nil else { return }
        self.model = model
        engine = AlertScheduler(store: model.store)
        center.delegate = self
        registerActions()
        BGTaskScheduler.shared.register(forTaskWithIdentifier: Self.identifier, using: .main) { [weak self] task in
            let completion = RefreshCompletion(task)
            let worker = _Concurrency.Task { @MainActor in
                guard let self else { completion.finish(false); return }
                await self.refresh()
                completion.finish(!_Concurrency.Task.isCancelled && self.failed.isEmpty)
            }
            task.expirationHandler = { worker.cancel(); completion.finish(false) }
        }
        requestRefresh()
    }

    private func registerActions() {
        let short = UNNotificationAction(identifier: "snooze10", title: "Snooze 10 min")
        let long = UNNotificationAction(identifier: "snooze60", title: "Snooze 1 hour")
        func category(_ name: String, _ action: UNNotificationAction) -> UNNotificationCategory {
            .init(identifier: name, actions: [action, short, long], intentIdentifiers: [])
        }
        center.setNotificationCategories([
            category("dl.task", .init(identifier: "complete", title: "Complete")),
            category("dl.private", .init(identifier: "complete", title: "Complete", options: .authenticationRequired)),
            category("dl.quickLog", .init(identifier: "log", title: "Log")),
            category("dl.log", .init(identifier: "log", title: "Log", options: [.foreground, .authenticationRequired]))
        ])
    }

    func requestRefresh() {
        guard engine != nil else { return }
        requested = true
        if running != nil { return }
        running = _Concurrency.Task { [weak self] in
            guard let self else { return }
            while self.requested {
                self.requested = false
                await self.reconcile()
            }
            self.running = nil
        }
    }
    func refresh() async {
        requestRefresh()
        await running?.value
    }
    func permissionChoice(_ allow: Bool) {
        defaults.set(true, forKey: Self.explainedKey)
        explain = false
        if allow {
            _Concurrency.Task {
                _ = try? await center.requestAuthorization(options: [.alert, .sound, .badge])
                await refresh()
            }
        }
    }
    func enable() {
        if permission == .notDetermined { explain = true }
        else if let url = URL(string: UIApplication.openNotificationSettingsURLString) { UIApplication.shared.open(url) }
    }
    private func reconcile() async {
        guard let engine else { return }
        let settings = await center.notificationSettings()
        permission = settings.authorizationStatus
        timeSensitive = settings.timeSensitiveSetting == .enabled
        let pending = await center.pendingNotificationRequests()
        var stale = Set<String>()
        var values: [String] = []
        for request in pending where request.identifier.hasPrefix("dl:") {
            guard let raw = request.content.userInfo["delivery"] as? String,
                  let item = try? JSONDecoder().decode(DeviceReminder.self, from: Data(raw.utf8)),
                  item.key == request.identifier,
                  !item.urgent || (request.content.interruptionLevel == .timeSensitive) == timeSensitive else {
                // Exclude malformed or outdated requests from the diff so valid replacements
                // are rebuilt. Remove them even when their owner was deleted in the meantime.
                stale.insert(request.identifier)
                continue
            }
            values.append(raw)
        }
        let plan = engine.prepare(pendingJson: "[" + values.joined(separator: ",") + "]", allowed: !unavailable)
        guard let batch = try? JSONDecoder().decode(ReminderReport.self, from: Data(plan.utf8)) else { return }
        report = batch
        if permission == .notDetermined && batch.hasAlerts && !defaults.bool(forKey: Self.explainedKey) {
            explain = true
        }
        stale.formUnion(batch.remove)
        if !stale.isEmpty { center.removePendingNotificationRequests(withIdentifiers: Array(stale)) }
        var failures = [String: String]()
        for item in batch.add {
            do { try await center.add(try item.request(timeSensitive: timeSensitive)) }
            catch { failures[item.key] = error.localizedDescription }
        }
        failed = Set(failures.keys)
        let json = (try? JSONEncoder().encode(failures)) ?? Data("{}".utf8)
        if !engine.acknowledge(revision: batch.revision, failuresJson: String(decoding: json, as: UTF8.self)) {
            requested = true
        }
        let request = BGAppRefreshTaskRequest(identifier: Self.identifier)
        request.earliestBeginDate = model?.now.addingTimeInterval(4 * 3600)
        if batch.hasAlerts || !failures.isEmpty { try? BGTaskScheduler.shared.submit(request) }
        else { BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: Self.identifier) }
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter,
        willPresent notification: UNNotification) async -> UNNotificationPresentationOptions {
        let silent = notification.request.content.interruptionLevel == .passive
        let banner = await report.banner
        return banner && !silent ? [.banner, .sound] : []
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse) async {
        guard let raw = response.notification.request.content.userInfo["delivery"] as? String else { return }
        let action = response.actionIdentifier
        let authenticated = response.notification.request.content.categoryIdentifier == "dl.private"
        await handle(raw, action: action, authenticated: authenticated)
    }
    private func handle(_ raw: String, action: String, authenticated: Bool) async {
        guard let model, let item = try? JSONDecoder().decode(DeviceReminder.self, from: Data(raw.utf8)) else { return }
        if action == "log" || (action == UNNotificationDefaultActionIdentifier && item.category != "task") {
            if item.isPrivate && !model.state.unlocked { guard await model.unlock() else { return } }
            do {
                model.openReminderLog(ownerId: item.ownerId, occurrenceId: item.occurrenceId,
                    alertId: item.alertId, quick: item.category == "quickLog" && !item.isPrivate && action == "log")
            }
        } else if action == UNNotificationDefaultActionIdentifier {
            if item.isPrivate && !model.state.unlocked { guard await model.unlock() else { return } }
            if model.state.item(item.ownerId) != nil { model.modal = nil; model.path = [.item(item.ownerId)] }
        } else {
            _ = engine?.respond(payload: raw, action: action, authenticated: authenticated)
            model.reload()
        }
        await refresh()
    }
}

private final class RefreshCompletion: @unchecked Sendable {
    private let lock = NSLock()
    private var task: BGTask?
    init(_ task: BGTask) { self.task = task }
    func finish(_ success: Bool) {
        lock.withLock {
            task?.setTaskCompleted(success: success)
            task = nil
        }
    }
}

// TRACKER_HOOK — replaced by the tracker entry presenter when trackers ship.
extension Planner {
    func openReminderLog(ownerId: String, occurrenceId: String, alertId: String, quick: Bool) {}
}
