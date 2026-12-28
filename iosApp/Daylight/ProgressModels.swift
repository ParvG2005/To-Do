import Foundation

// What the shared core says about the person, their goals and their progress. Nothing here is worked out on the phone.

/// The name and whether it shows. `name` is there for Edit profile even while it is hidden.
struct Person: Decodable, Equatable {
    var name: String?
    var showName = true, asked = true
    var greetingName, initials: String?
}
struct FirstStep: Decodable, Equatable { let id: String; let done, dismissed: Bool }

/// The settings of a goal, as the builder holds and saves them.
struct GoalDraft: Codable, Equatable {
    var id: String?
    var metric: String
    var target: Double?
    var period: String?
    var atMost = false
    var listId, tag, priority, start, end, trackerId, fieldId: String?
}
struct GoalResult: Decodable, Equatable {
    let start, end: String
    let running: Bool
    let value: Double
    var target: Double?
    let atMost: Bool
    var percent: Int?
    var outOf: Double?
    /// `met` is settled, `onTarget` is where it stands. Both are nil while there is nothing to judge.
    var met, onTarget: Bool?
    var ids = [String](), open = [String]()
}
struct GoalComparison: Decodable, Equatable {
    let start, end: String
    let partial, nothing: Bool
    let value: Double
    let difference: Double
    var points: Int?
}
struct Goal: Decodable, Identifiable, Equatable {
    let id, metric: String
    var target: Double?
    let period: String
    let atMost: Bool
    var listId, tag, priority, start, end, trackerId, fieldId: String?
    let pinned, paused, archived: Bool
    let result: GoalResult
    var compared: GoalComparison?
    var draft: GoalDraft {
        GoalDraft(id: id, metric: metric, target: target, period: period, atMost: atMost, listId: listId, tag: tag, priority: priority,
                  start: start, end: end, trackerId: trackerId, fieldId: fieldId)
    }
}

/// The days My progress is about, and what narrows them.
struct ProgressRequest: Codable, Hashable {
    var period = "day"
    var date, start, end: String?
    var against = "previous"
    var againstStart, againstEnd, listId, tag, priority: String?
}
struct ProgressReport: Decodable {
    let period: String
    let current, earlier: PeriodProgress
    let changes: [ProgressChange]
    let sameLength, enoughData: Bool
    var now: ProgressNow?
    let goals: [Goal]
    let deleted: [String]
}
/// Every list holds the ids of its items, so a number is the size of its list and can open it.
struct PeriodProgress: Decodable {
    let start, end: String
    let partial: Bool
    let length: Int
    let approximate: Bool
    let planned, done: [String]
    var percent: Int?
    let ahead, added, finished, remaining, onTime, late: [String]
    var onTimePercent: Int?
    let noDeadline, postponed, postponedOften, carriedOver, missed, skipped: [String]
    let minutes, minutesAhead, privateMinutes, privateCount: Int
    let overloaded, busiest: [String]
    let conflicts, repeatedConflicts: [ProgressConflict]
    let byList, byPriority: [ProgressShare]
    let days: [DayProgress]
    /// Measured in Focus, on these tasks. Never part of the planned time.
    let focusMinutes: Int
    let focused: [String]
}
struct DayProgress: Decodable, Identifiable {
    struct Room: Decodable { let date: String; let free: Int }
    let date: String
    let approximate: Bool
    let planned, done: [String]
    var percent: Int?
    let added, finished, postponed, carriedOver, missed, skipped: [String]
    let minutes, privateMinutes, privateCount, load: Int
    /// nil: none set.
    var capacity: Int?
    let closed: Bool
    let over, focusMinutes: Int
    var room: Room?
    var id: String { date }
}
struct ProgressConflict: Decodable, Hashable { let first, second: String; let dates: [String] }
struct ProgressShare: Decodable { var key: String?; let minutes: Int; let planned, done: [String] }
struct ProgressChange: Decodable {
    let what: String
    let now, before, difference: Int
    var points: Int?
    let nothing: Bool
    let nowPerDay, beforePerDay: Double
    var better: Bool?
}
struct ProgressNow: Decodable { let overdue, coming, carriedOver: [String] }
