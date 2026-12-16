import Foundation
import Observation

enum ProPlan: String, CaseIterable {
    case yearly, monthly
    var name: String { self == .yearly ? "Yearly" : "Monthly" }
    var price: String { self == .yearly ? "$19.99 / year" : "$1.99 / month" }
}

/// Local preview state only. Release builds do not infer access from UserDefaults.
@MainActor @Observable final class DaylightPro {
    private(set) var plan: ProPlan?
    private(set) var available = false
    /// When the local preview ends (one year or month after activation).
    private(set) var until: Date?
    var notice: String?
    private let defaults: UserDefaults
    private let key = "DaylightPro.demo."
    #if DEBUG
    let demo = true
    #else
    let demo = false
    #endif

    init(defaults: UserDefaults = .standard, arguments: [String] = ProcessInfo.processInfo.arguments) {
        if arguments.contains("-ui-testing"), let isolated = UserDefaults(suiteName: "Daylight.UI.\(UUID())") {
            self.defaults = isolated
        } else {
            self.defaults = defaults
        }
        #if DEBUG
        if arguments.contains("-daylight-assistant-preview") {
            plan = .yearly
            available = true
        } else if !arguments.contains("-daylight-paywall-preview") {
            refresh()
        }
        #endif
    }

    func refresh() {
        #if DEBUG
        guard let saved = defaults.string(forKey: key + "plan") else { return }
        guard let until = defaults.object(forKey: key + "until") as? Date, until > .now else {
            lapse()
            return
        }
        plan = ProPlan(rawValue: saved)
        self.until = until
        available = plan != nil && !defaults.bool(forKey: key + "paused")
        #endif
    }

    func activate(_ selected: ProPlan) {
        #if DEBUG
        let unit: Calendar.Component = selected == .yearly ? .year : .month
        guard let until = Calendar.current.date(byAdding: unit, value: 1, to: .now) else { return }
        defaults.set(selected.rawValue, forKey: key + "plan")
        defaults.set(until, forKey: key + "until")
        defaults.set(false, forKey: key + "paused")
        defaults.set(false, forKey: "assistant.orb.hidden")
        refresh()
        notice = "Pro preview activated on this device. No charge."
        #endif
    }

    func pause() {
        #if DEBUG
        defaults.set(true, forKey: key + "paused")
        available = false
        notice = "Preview paused. Restore Purchases to resume it."
        #endif
    }

    func restore() {
        #if DEBUG
        defaults.set(false, forKey: key + "paused")
        refresh()
        notice = available ? "Local Pro preview restored." : "No active preview to restore."
        #endif
    }

    func lapse() {
        #if DEBUG
        for keyName in ["plan", "until", "paused"] { defaults.removeObject(forKey: key + keyName) }
        plan = nil
        until = nil
        available = false
        notice = "Preview ended. Your tasks, plans and trackers are unchanged."
        #endif
    }
}
