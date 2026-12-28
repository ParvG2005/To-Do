#if DEBUG
import Foundation
import SQLite3
import DaylightShared

/// Moves everything in a library file into the past, for tests: work done now becomes work done last week.
/// Never part of a release.
enum LibraryAge {
    static func move(_ path: String, days: Int) {
        guard days > 0 else { return }
        var db: OpaquePointer?
        guard sqlite3_open(path, &db) == SQLITE_OK else { return }
        defer { sqlite3_close(db) }
        for (table, id, columns) in [("entity", "rowid", ["key", "payload"]), ("operation", "seq", ["created", "changes"]), ("profile", "rowid", ["value"])] {
            var rows = [(Int64, [String])](), query: OpaquePointer?
            sqlite3_prepare_v2(db, "SELECT \(id), \(columns.joined(separator: ", ")) FROM \(table)", -1, &query, nil)
            while sqlite3_step(query) == SQLITE_ROW {
                rows.append((sqlite3_column_int64(query, 0), columns.indices.map { String(cString: sqlite3_column_text(query, Int32($0 + 1))) }))
            }
            sqlite3_finalize(query)
            for (row, values) in rows {
                var change: OpaquePointer?
                sqlite3_prepare_v2(db, "UPDATE \(table) SET \(columns.map { "\($0) = ?" }.joined(separator: ", ")) WHERE \(id) = \(row)", -1, &change, nil)
                for (i, value) in values.enumerated() {
                    sqlite3_bind_text(change, Int32(i + 1), earlier(value, by: days), -1, unsafeBitCast(-1, to: sqlite3_destructor_type.self))
                }
                sqlite3_step(change)
                sqlite3_finalize(change)
            }
        }
    }
    /// The running Focus session went on, or began, this many minutes earlier. The rest of the library stays.
    static func focus(_ path: String, minutes: Int) {
        guard minutes > 0 else { return }
        var db: OpaquePointer?, query: OpaquePointer?, change: OpaquePointer?
        guard sqlite3_open(path, &db) == SQLITE_OK else { return }
        defer { sqlite3_close(db) }
        sqlite3_prepare_v2(db, "SELECT value FROM profile WHERE key = 'focus'", -1, &query, nil)
        guard sqlite3_step(query) == SQLITE_ROW, let value = sqlite3_column_text(query, 0).map({ String(cString: $0) }) else { sqlite3_finalize(query); return }
        sqlite3_finalize(query)
        guard var session = (try? JSONSerialization.jsonObject(with: Data(value.utf8))) as? [String: Any], let since = session["since"] as? Int64 else { return }
        session["since"] = since - Int64(minutes) * 60_000
        if var up = session["uptime"] as? [String: Any], let ms = up["ms"] as? Int64 { up["ms"] = ms - Int64(minutes) * 60_000; session["uptime"] = up }
        guard let text = try? JSONSerialization.data(withJSONObject: session) else { return }
        sqlite3_prepare_v2(db, "UPDATE profile SET value = ? WHERE key = 'focus'", -1, &change, nil)
        sqlite3_bind_text(change, 1, String(decoding: text, as: UTF8.self), -1, unsafeBitCast(-1, to: sqlite3_destructor_type.self))
        sqlite3_step(change)
        sqlite3_finalize(change)
    }
    /// Dates such as 2026-12-15 and moments in milliseconds, wherever they stand in the stored text.
    private static func earlier(_ text: String, by days: Int) -> String {
        text.replacing(/\b\d{4}-\d{2}-\d{2}/) { found in
            String(found.output).planDate.map { Dates.day($0.daysLater(-days)) } ?? String(found.output)
        }.replacing(/\b1\d{12}\b/) { found in
            Int64(found.output).map { String($0 - Int64(days) * 86_400_000) } ?? String(found.output)
        }
    }
}

/// The library the tests and pictures of My progress share: a student in the third day of a week, with a week behind them.
/// It is built day by day, and every day that is over is moved back by one.
@MainActor struct SampleLibrary {
    private struct Work {
        let title, list: String
        /// Days from today: when it is planned, when it is due and when it was done.
        let day: Int
        let time: String?
        let minutes: Int
        var due, done: Int?
        var priority = "none"
        var tag: String?
    }
    private static let before = [
        Work(title: "Aptitude set 1", list: "Placement", day: -9, time: "09:00", minutes: 90, due: -8, done: -9, priority: "high", tag: "practice"),
        Work(title: "Operating systems notes", list: "Semester", day: -9, time: "14:00", minutes: 120, done: -9),
        Work(title: "Resume draft", list: "Placement", day: -8, time: "10:00", minutes: 120, due: -7, done: -8, priority: "high"),
        Work(title: "Lab record 6", list: "Semester", day: -8, time: "15:00", minutes: 60, due: -7, done: -6, priority: "medium"),
        Work(title: "Array problems", list: "Placement", day: -7, time: "09:00", minutes: 90, done: -7, priority: "medium", tag: "practice"),
        Work(title: "Groceries", list: "Home", day: -7, time: "18:00", minutes: 45),
        Work(title: "DBMS assignment", list: "Semester", day: -6, time: "10:00", minutes: 150, due: -5, done: -5, priority: "high"),
        Work(title: "Mock interview 1", list: "Placement", day: -5, time: "16:00", minutes: 60, done: -5, priority: "high"),
        Work(title: "Laundry", list: "Home", day: -4, time: "11:00", minutes: 45, done: -4),
        Work(title: "Aptitude set 2", list: "Placement", day: -4, time: "15:00", minutes: 90, due: -3, priority: "medium", tag: "practice")
    ]
    private static let week = [
        Work(title: "Linked list problems", list: "Placement", day: -2, time: "09:00", minutes: 90, done: -2, priority: "medium", tag: "practice"),
        Work(title: "Resume review", list: "Placement", day: -2, time: "14:00", minutes: 60, due: -1, done: -2, priority: "high"),
        Work(title: "Lab record 7", list: "Semester", day: -2, time: "16:00", minutes: 60, due: 0, done: -1, priority: "medium"),
        Work(title: "Computer networks notes", list: "Semester", day: -1, time: "10:00", minutes: 120, done: -1),
        Work(title: "Aptitude set 3", list: "Placement", day: -1, time: "15:00", minutes: 90, due: 0, priority: "medium", tag: "practice"),
        Work(title: "Hostel fee", list: "Home", day: -1, time: nil, minutes: 30, due: -2, priority: "high"),
        Work(title: "Graph problems", list: "Placement", day: 0, time: "09:00", minutes: 60, done: 0, priority: "medium", tag: "practice"),
        Work(title: "Mock interview 2", list: "Placement", day: 0, time: "11:00", minutes: 60, due: 0, priority: "high"),
        Work(title: "Seminar slides", list: "Semester", day: 0, time: "11:30", minutes: 90, due: 2, priority: "high"),
        Work(title: "Compiler design assignment", list: "Semester", day: 1, time: "09:00", minutes: 180, due: 2, priority: "high"),
        Work(title: "Company research", list: "Placement", day: 1, time: "13:00", minutes: 90, priority: "medium"),
        Work(title: "Tree problems", list: "Placement", day: 1, time: "15:00", minutes: 180, priority: "medium", tag: "practice"),
        Work(title: "Groceries again", list: "Home", day: 2, time: "18:00", minutes: 45),
        Work(title: "Aptitude set 4", list: "Placement", day: 3, time: "10:00", minutes: 90, due: 4, priority: "low", tag: "practice")
    ]

    static func build(_ path: String) {
        for day in -10...0 {
            live(day, FactoryKt.openStore(path: path))
            if day < 0 { LibraryAge.move(path, days: 1) }
        }
    }
    private struct Shot: Decodable {
        struct Task: Decodable { let id, title: String; let blocks: [WorkBlock] }
        struct Named: Decodable { let id, name: String }
        struct Tracking: Decodable { let trackers: [Named] }
        let tasks: [Task]
        let lists: [Named]
        let tracking: Tracking
    }
    /// What happened on one day, done while that day is today.
    private static func live(_ today: Int, _ store: DaylightStore) {
        func day(_ n: Int) -> String { Dates.day(Date.now.daysLater(n - today)) }
        func reply(_ text: String) { assert(text.contains("\"ok\":true"), text) }
        func json(_ value: Any) -> String { (try? JSONSerialization.data(withJSONObject: value)).map { String(decoding: $0, as: UTF8.self) } ?? "" }
        func send(_ op: String, _ fields: [String: Any]) { reply(store.execute(command: json(fields.merging(["op": op]) { $1 }))) }
        func shot() -> Shot? { try? JSONDecoder().decode(Shot.self, from: Data(store.snapshot().utf8)) }
        func id(_ title: String) -> String { shot()?.tasks.first { $0.title == title }?.id ?? "" }
        func plan(_ work: [Work]) {
            let lists = shot()?.lists ?? []
            for w in work {
                var fields: [String: Any] = ["title": w.title, "priority": w.priority, "tags": [w.tag].compactMap(\.self),
                                             "block": WorkBlock(date: day(w.day), time: w.time, zone: w.time == nil ? nil : TimeZone.current.identifier, durationMin: w.minutes).payload]
                fields["listId"] = lists.first { $0.name == w.list }?.id
                fields["deadline"] = w.due.map { ["date": day($0)] }
                send("createTask", fields)
            }
        }
        func move(_ title: String, _ to: Int) {
            guard let task = shot()?.tasks.first(where: { $0.title == title }), var block = task.blocks.first else { return }
            block.date = day(to); block.time = "18:00"; block.epochMillis = nil
            send("editBlock", ["id": task.id, "block": block.payload, "scope": "all"])
        }
        if today == -10 {
            // Today is the third day of the week, whatever day it is.
            send("settings", ["timeFormat": "12", "firstWeekday": (Calendar.current.component(.weekday, from: .now) + 4) % 7 + 1, "capacity": Array(repeating: 360, count: 7)])
            reply(store.saveProfile(profile: json(["name": "Asha"])))
            for (name, color) in [("Placement", "blue"), ("Semester", "plum"), ("Home", "moss")] { send("createList", ["name": name, "color": color]) }
            send("createTask", ["title": "Morning run", "block": WorkBlock(date: day(-9), time: "06:30", zone: TimeZone.current.identifier).payload,
                                "repeatRule": RepeatRule(startDate: day(-9)).payload])
            let list = shot()?.lists.first { $0.name == "Placement" }?.id ?? ""
            for goal in [["metric": "finish", "target": 8, "period": "week", "listId": list], ["metric": "overload", "target": 1, "period": "week", "atMost": true],
                         ["metric": "deadlines", "target": 90, "period": "week"]] as [[String: Any]] { reply(store.saveGoal(goal: json(goal))) }
            struct Goals: Decodable { let goals: [Goal] }
            for goal in (try? JSONDecoder().decode(Goals.self, from: Data(store.goals(date: nil).utf8)))?.goals.prefix(2) ?? [] { reply(store.pinGoal(id: goal.id, pinned: true)) }
            plan(before)
        }
        if today == -8 { move("Groceries", -6) }
        if today == -6 { move("Groceries", -3) }
        if today == -3 { move("Aptitude set 2", -2); plan(week) }
        for w in before + week where w.done == today { send("completeTasks", ["ids": [id(w.title)], "done": true]) }
        if [-9, -8, -6, -5, -2, -1, 0].contains(today) {
            let run = id("Morning run")
            send("completeTasks", ["ids": [run], "done": true, "occurrenceId": "\(run)@\(day(today))"])
        }
    }
}
#endif
