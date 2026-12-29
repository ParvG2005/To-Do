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

    /// `format` is the person's Time format setting: "12", "24" or "system".
    func label(_ format: String) -> String {
        if kind == "ready-to-start" { return "Ready to start" }
        if let epochMillis {
            let date = Date(timeIntervalSince1970: Double(epochMillis) / 1000)
            return date.label("d MMM") + " " + Dates.clock(date, format)
        }
        if daysBefore != 0 {
            let days = daysBefore == 1 ? "1 day before" : "\(daysBefore) days before"
            return days + (time.map { " · " + $0.reminderTime(format) } ?? "")
        }
        if let time { return "On the day · " + time.reminderTime(format) }
        let target = anchor == "deadline" ? "deadline" : anchor == "block" ? "block start" : "occurrence start"
        if offsetMin == 0 { return "At " + target }
        return "\(abs(offsetMin).reminderInterval) \(offsetMin < 0 ? "before" : "after") " + target
    }
}
extension Int {
    var reminderInterval: String { self % 60 == 0 ? (self == 60 ? "1 hour" : "\(self / 60) hours") : "\(self) min" }
}
extension String {
    /// An "HH:mm" string shown in the person's Time format setting.
    func reminderTime(_ format: String) -> String {
        guard let date = Dates.format("HH:mm").date(from: self) else { return self }
        return Dates.clock(date, format)
    }
}
struct DefaultReminders: Codable {
    var recurringMin: Int? = 0
    var timedMin: Int? = 0, dateTime: String? = "09:00", blockMin: Int? = 0, allDayTime: String? = "09:00"
    var urgent = true, quiet = false, quietFrom = "22:00", quietTo = "07:00", banner = true
    var command: [String: Any] {
        var result = payload
        for key in ["recurringMin", "timedMin", "dateTime", "blockMin", "allDayTime"] where result[key] == nil {
            result[key] = NSNull()
        }
        return result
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
    /// The alerts with at least one date that is scheduled, as "task/alert".
    var ringing = Set<String>()
    /// `kept` is what the phone had already, and `failed` what it refused.
    static func ringing(kept: [DeviceReminder], _ report: ReminderReport, failed: Set<String> = []) -> Set<String> {
        Set((kept.filter { !report.remove.contains($0.key) } + report.add).filter { !failed.contains($0.key) }.map { $0.ownerId + "/" + $0.alertId })
    }
    /// The alerts of a task that will not ring. A repeat always has later dates that wait their turn, which is no fault.
    func silent(_ id: String) -> [String] { (report.beyond[id] ?? []).filter { !ringing.contains(id + "/" + $0) } }
    var waiting: [String] { report.beyond.keys.filter { !silent($0).isEmpty }.sorted() }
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
                if let planner = self.model { await planner.health.refresh(planner) }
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
            category("dl.log", .init(identifier: "log", title: "Log", options: [.foreground, .authenticationRequired])),
            .init(identifier: FocusAlert.category, actions: [
                .init(identifier: "more", title: "Add \(FocusSurface.more) min"), .init(identifier: "finish", title: "Finish")
            ], intentIdentifiers: [])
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
        var values: [String] = [], kept: [DeviceReminder] = []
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
            kept.append(item)
        }
        let plan = engine.prepare(pendingJson: "[" + values.joined(separator: ",") + "]", allowed: !unavailable)
        guard let batch = try? JSONDecoder().decode(ReminderReport.self, from: Data(plan.utf8)) else { return }
        report = batch
        ringing = Self.ringing(kept: kept, batch)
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
        if !failed.isEmpty { ringing = Self.ringing(kept: kept, batch, failed: failed) }
        let json = (try? JSONEncoder().encode(failures)) ?? Data("{}".utf8)
        if !engine.acknowledge(revision: batch.revision, failuresJson: String(decoding: json, as: UTF8.self)) {
            requested = true
        }
        let request = BGAppRefreshTaskRequest(identifier: Self.identifier)
        request.earliestBeginDate = model?.now.addingTimeInterval(4 * 3600)
        if batch.hasAlerts || !failures.isEmpty { try? BGTaskScheduler.shared.submit(request) }
        else { BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: Self.identifier) }
        FocusSurface.reminders = batch.scheduled
        await FocusSurface.refresh()
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter,
        willPresent notification: UNNotification) async -> UNNotificationPresentationOptions {
        let silent = notification.request.content.interruptionLevel == .passive
        let banner = await report.banner
        return banner && !silent ? [.banner, .sound] : []
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse) async {
        if let session = response.notification.request.content.userInfo[FocusAlert.key] as? String {
            await FocusSurface.answer(response.actionIdentifier, session)
            return
        }
        guard let raw = response.notification.request.content.userInfo["delivery"] as? String else { return }
        let action = response.actionIdentifier
        let authenticated = response.notification.request.content.categoryIdentifier == "dl.private"
        await handle(raw, action: action, authenticated: authenticated)
    }
    private func handle(_ raw: String, action: String, authenticated: Bool) async {
        guard let model, let item = try? JSONDecoder().decode(DeviceReminder.self, from: Data(raw.utf8)) else { return }
        if action == "log" || action == UNNotificationDefaultActionIdentifier { model.visit() }
        if action == "log" || (action == UNNotificationDefaultActionIdentifier && item.category != "task") {
            if item.isPrivate && !model.state.unlocked { guard await model.unlock() else { return } }
            do {
                model.openReminderLog(ownerId: item.ownerId, occurrenceId: item.occurrenceId,
                    alertId: item.alertId, quick: item.category == "quickLog" && !item.isPrivate && action == "log")
            }
        } else if action == UNNotificationDefaultActionIdentifier {
            if item.isPrivate && !model.state.unlocked { guard await model.unlock() else { return } }
            if model.state.item(item.ownerId) != nil { model.leaveDraft { model.modal = nil; model.path = [.item(item.ownerId)] } }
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
