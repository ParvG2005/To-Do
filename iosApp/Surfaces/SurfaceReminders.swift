import Foundation
import class DaylightShared.AlertScheduler
import class DaylightShared.DaylightStore
@preconcurrency import UserNotifications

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

/// A widget process cannot present a permission prompt. Reconcile existing grants and
/// leave the first-use explanation to the main app on the next foreground transition.
@MainActor
enum SurfaceReminders {
    private struct ChangeSet: Decodable {
        let revision: Int64
        let remove: [String]
        let add: [DeviceReminder]
    }
    private static var worker: Task<Void, Never>?
    private static var requested = false
    static func refresh(store: DaylightStore) async {
        requested = true
        if let worker { await worker.value; return }
        let job = Task { @MainActor in
            let engine = AlertScheduler(store: store)
            while requested {
                requested = false
                await reconcile(engine)
            }
            worker = nil
        }
        worker = job
        await job.value
    }
    private static func reconcile(_ engine: AlertScheduler) async {
        let center = UNUserNotificationCenter.current()
        let settings = await center.notificationSettings()
        let sensitive = settings.timeSensitiveSetting == .enabled
        let allowed = [.authorized, .provisional, .ephemeral].contains(settings.authorizationStatus)
        let pending = await center.pendingNotificationRequests()
        var stale = Set<String>()
        var values = [String]()
        for request in pending where request.identifier.hasPrefix("dl:") {
            guard let raw = request.content.userInfo["delivery"] as? String,
                  let item = try? JSONDecoder().decode(DeviceReminder.self, from: Data(raw.utf8)),
                  item.key == request.identifier,
                  !item.urgent || (request.content.interruptionLevel == .timeSensitive) == sensitive else {
                stale.insert(request.identifier)
                continue
            }
            values.append(raw)
        }
        let result = engine.prepare(pendingJson: "[" + values.joined(separator: ",") + "]", allowed: allowed)
        guard let changes = try? JSONDecoder().decode(ChangeSet.self, from: Data(result.utf8)) else { return }
        stale.formUnion(changes.remove)
        if !stale.isEmpty { center.removePendingNotificationRequests(withIdentifiers: Array(stale)) }
        var errors = [String: String]()
        for item in changes.add {
            do { try await center.add(try item.request(timeSensitive: sensitive)) }
            catch { errors[item.key] = error.localizedDescription }
        }
        let json = (try? JSONEncoder().encode(errors)) ?? Data("{}".utf8)
        if !engine.acknowledge(revision: changes.revision, failuresJson: String(decoding: json, as: UTF8.self)) {
            requested = true
        }
    }
}
