import Foundation

// Plan's days that are over, and what was finished on any day, as My progress counts them. The plan itself only knows
// how things stand now: it loses the work of a list that was archived since, and it counted every step of a project.

extension Planner {
    private func history(_ start: Date, _ end: Date, _ list: String?, _ tag: String?) -> ProgressRequest {
        ProgressRequest(period: "custom", start: Dates.day(start), end: Dates.day(end), listId: list, tag: tag)
    }
    func readHistory(_ start: Date, _ end: Date, list: String? = nil, tag: String? = nil) async {
        await readProgress(history(start, end, list, tag))
    }
    /// What these days held, or nil while it hasn't been read.
    func recorded(_ start: Date, _ end: Date, list: String? = nil, tag: String? = nil) -> PeriodProgress? {
        progress(history(start, end, list, tag))?.progress?.current
    }
    /// The plan of these days. A day counts what was finished on it, once each and as its own time zone had it, and a day
    /// that is over keeps the work and the capacity it had.
    func planned(_ start: Date, _ end: Date, list: String? = nil, tag: String? = nil) -> PlanReport {
        guard let was = recorded(start, end, list: list, tag: tag) else { return report(start, end, list: list, tag: tag) }
        let raw = store.plan(start: Dates.day(start), end: Dates.day(end), listId: list, tag: tag), today = Dates.day(now)
        guard var plan = (try? JSONSerialization.jsonObject(with: Data(raw.utf8))) as? [String: Any], var days = plan["days"] as? [[String: Any]] else {
            return report(start, end, list: list, tag: tag)
        }
        let past = Dictionary(uniqueKeysWithValues: was.days.map { ($0.date, $0) })
        for i in days.indices {
            guard let date = days[i]["date"] as? String, let day = past[date] else { continue }
            days[i]["completed"] = day.finished.count
            guard date < today else { continue }
            days[i]["minutes"] = day.minutes + day.privateMinutes
            days[i]["capacity"] = day.capacity ?? 0
            days[i]["capacitySet"] = day.capacity != nil
            days[i]["closed"] = day.closed
        }
        plan["days"] = days
        plan["completed"] = was.finished.count
        for total in ["minutes", "capacity"] { plan[total] = days.reduce(0) { $0 + ($1[total] as? Int ?? 0) } }
        guard let data = try? JSONSerialization.data(withJSONObject: plan), let counted = try? JSONDecoder().decode(PlanReport.self, from: data) else {
            return report(start, end, list: list, tag: tag)
        }
        return counted
    }
}
