#if DEBUG
import Foundation

/// The trackers that tests and pictures share: three weeks of water, a favourite, a limit, a list to choose from and doses.
/// Never part of a release.
@MainActor enum TrackerSample {
    static func build(_ path: String) {
        let app = Planner(path: path)
        app.send("settings", ["timeFormat": "12", "firstWeekday": 2])
        @discardableResult func add(_ kind: String, _ change: (inout Tracker) -> Void = { _ in }) -> Tracker? {
            guard var t = app.state.tracking.starters.first(where: { $0.starterKind == kind }) else { return nil }
            change(&t)
            let old = Set(app.state.tracking.trackers.map(\.id))
            app.send("saveTracker", ["tracker": t.payload])
            return app.state.tracking.trackers.first { !old.contains($0.id) }
        }
        func log(_ t: Tracker?, _ field: String, _ value: Double, daysAgo: Int, minutes: Int = 0) {
            guard let t else { return }
            let same = app.now.daysLater(-daysAgo)
            // Just after midnight, a few minutes ago is still that day.
            let at = max(Calendar.current.startOfDay(for: same), same.addingTimeInterval(Double(-minutes * 60)))
            app.send("logEntry", ["trackerId": t.id, "at": Int64(at.timeIntervalSince1970 * 1000), "values": [TrackValue(fieldId: field, value: value.formatted(.number.grouping(.never))).payload]])
        }
        let water = add("water")
        for (n, amount) in [3.0, 7, 8, 5, 8, 8, 2, 0, 0, 8, 6, 8, 8, 4, 0, 8, 7, 8].enumerated() where amount > 0 {
            log(water, "amount", n == 0 ? amount : amount - 1, daysAgo: n, minutes: 8)
            if n > 0 { log(water, "amount", 1, daysAgo: n, minutes: 6) }
        }
        app.send("excuseDays", ["start": Dates.day(app.now.daysLater(-8)), "end": Dates.day(app.now.daysLater(-7)), "trackerId": water?.id ?? ""])
        let calm = add("meditation")
        for n in 1..<5 { log(calm, "duration", 10, daysAgo: n) }
        let coffee = add("water") { t in
            t.name = "Coffee"; t.starterKind = nil; t.icon = "cup.and.saucer"; t.color = "olive"
            t.fields[0].name = "Cups"; t.fields[0].unit = "cups"; t.fields[0].displayUnit = "cups"
            t.goal?.target = 2; t.goal?.atMost = true
        }
        for (n, cups) in [2.0, 3, 1].enumerated() { log(coffee, "amount", cups, daysAgo: n + 1) }
        add("reading")
        add("medication") { t in
            t.name = "Vitamin D"; t.isPrivate = false
            if let dose = t.fields.firstIndex(where: { $0.id == "dose" }) { t.fields[dose].defaultValue = "10" }
            t.repeatRule?.times = ["00:05", "00:10"]
        }
        if let calm { _ = app.choose(TrackerChoices(trackerId: calm.id, favorite: true), "") }
        if let water { _ = app.choose(TrackerChoices(trackerId: water.id, milestones: true), "") }
    }
}
#endif
