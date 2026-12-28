import Foundation
import DaylightShared

/// One line of the Now & Next widget.
struct NowRow: Identifiable, Equatable, Sendable {
    /// What the system draws by itself, so that it keeps running between two reads.
    enum Clock: Equatable, Sendable { case down(from: Date, to: Date), up(from: Date) }
    /// "Now", "Next" or "Focus".
    let id: String
    /// "until 11 AM", or nil when `clock` stands there.
    let detail: String?
    let title: String
    /// What a tap opens.
    let route: String
    var locked = false
    var clock: Clock?
    var url: URL? { URL(string: "daylight://" + route) }
}
/// What is planned now and next, and a running Focus session before both. It stays true until `until`.
struct NowNext: Equatable, Sendable {
    let appearance: String
    let rows: [NowRow]
    let until: Date
    static func empty(_ now: Date) -> Self { Self(appearance: "system", rows: [], until: now.addingTimeInterval(3600)) }
}

private struct SurfaceFocus: Decodable {
    struct Session: Decodable {
        let state: String
        let locked: Bool
        var taskId, title: String?
        let startedAt: Int64
        var length: Int64?
        var countFrom, endsAt: Int64?
    }
    var session: Session?
}
private struct SurfaceNow: Decodable {
    struct Item: Decodable {
        var taskId, title: String?
        let locked: Bool
        let kind: String
        let start: Int64
        var end: Int64?
    }
    struct View: Decodable { var now, next: Item?; let until: Int64 }
    let focus: View
}

extension SurfaceBridge {
    /// Read with the locked store, so nothing here names Private work.
    static func nowNext(at now: Date) throws -> NowNext {
        let db = try store(), look = try look()
        let view = try JSONDecoder().decode(SurfaceNow.self, from: Data(db.nowAndNext().utf8)).focus
        let session = try JSONDecoder().decode(SurfaceFocus.self, from: Data(db.focusSession().utf8)).session
        func date(_ ms: Int64) -> Date { Date(timeIntervalSince1970: Double(ms) / 1000) }
        func time(_ ms: Int64) -> String {
            let at = date(ms), clock = clock(at, look.timeFormat), day = Self.day(at)
            if day == Self.day(now) { return clock }
            if day == Self.day(Calendar.current.date(byAdding: .day, value: 1, to: now) ?? now) { return "tomorrow " + clock }
            let f = DateFormatter()
            f.locale = Locale(identifier: "en_US_POSIX"); f.dateFormat = "EEE d MMM"
            return f.string(from: at) + " " + clock
        }
        func row(_ name: String, _ item: SurfaceNow.Item, _ detail: String?) -> NowRow {
            // Private work has no name, no id and no way in.
            guard !item.locked, let id = item.taskId else { return NowRow(id: name, detail: detail, title: "Private", route: "today", locked: true) }
            return NowRow(id: name, detail: detail, title: item.title ?? "", route: "task/" + id)
        }
        var rows = [NowRow]()
        if let s = session {
            let ends = s.endsAt.map(date)
            var detail: String?, clock: NowRow.Clock?
            switch s.state {
            case "paused": detail = "paused"
            case "over": detail = "time is up"
            default:
                if let ends { clock = .down(from: min(now, ends), to: ends) }
                else { clock = .up(from: date(s.countFrom ?? s.startedAt)) }
            }
            rows.append(NowRow(id: "Focus", detail: detail, title: s.locked ? "Private" : s.title ?? "Focus timer", route: "focus", locked: s.locked, clock: clock))
        }
        // The task in the session is not said twice, neither for now nor for later.
        func apart(_ item: SurfaceNow.Item) -> Bool { item.taskId == nil || item.taskId != session?.taskId }
        if let item = view.now, apart(item) { rows.append(row("Now", item, item.end.map { "until " + time($0) })) }
        if let item = view.next, apart(item) { rows.append(row("Next", item, (item.kind == "deadline" ? "due " : "") + time(item.start))) }
        let until = [view.until, session?.state == "running" ? session?.endsAt : nil].compactMap(\.self).min() ?? view.until
        // Never at once, so that a clock that runs behind can't make it read again and again.
        return NowNext(appearance: look.appearance, rows: rows, until: max(date(until), now.addingTimeInterval(30)))
    }
    /// "9 AM", "9:30 AM" or "09:30", as the app writes it.
    private static func clock(_ date: Date, _ mode: String) -> String {
        let system = DateFormatter.dateFormat(fromTemplate: "j", options: 0, locale: .current) ?? "a"
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = mode == "24" || (mode != "12" && !system.contains("a")) ? "HH:mm" : Calendar.current.component(.minute, from: date) == 0 ? "h a" : "h:mm a"
        return f.string(from: date)
    }
}
