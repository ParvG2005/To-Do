import Foundation
import DaylightShared

/// Reads that take the whole library. The shared store can be read from any thread.
struct ProgressReader: @unchecked Sendable {
    let store: DaylightStore
    func goals() -> [Goal]? {
        struct Reply: Decodable { let goals: [Goal] }
        return (try? JSONDecoder().decode(Reply.self, from: Data(store.goals(date: nil).utf8)))?.goals
    }
    /// The plan of one day as it stands now.
    func plan(_ date: String) -> PlanReport? {
        try? JSONDecoder().decode(PlanReport.self, from: Data(store.plan(start: date, end: date, listId: nil, tag: nil).utf8))
    }
    func progress(_ request: ProgressRequest) -> ProgressAnswer? {
        guard let data = try? JSONEncoder().encode(request) else { return nil }
        return try? JSONDecoder().decode(ProgressAnswer.self, from: Data(store.progress(request: String(decoding: data, as: UTF8.self)).utf8))
    }
}
/// The report, or why these dates can't be read.
struct ProgressAnswer: Decodable { var progress: ProgressReport?; var error: String? }

/// The last answer to each question about the whole library. It stays until the library changes, Private locks or opens,
/// or a minute passes, and it is on screen while the next one is worked out. An answer read with Private open is never
/// shown once it is locked.
@Observable @MainActor final class ProgressBook {
    struct Stamp: Hashable { let change: Int64?; let undone: Bool; let minute: Int; let zone: String }
    private struct Kept { var stamp: Stamp; let unlocked: Bool; let order: Int; let answer: any Sendable }
    private var kept = [String: Kept]()
    /// How often the shared core was asked. For the tests.
    @ObservationIgnored private(set) var reads = 0

    func last<Answer>(_ what: String, unlocked: Bool) -> Answer? {
        kept[what].flatMap { $0.unlocked == unlocked ? $0.answer as? Answer : nil }
    }
    func read<Answer: Sendable>(_ what: String, _ model: Planner, _ ask: @escaping @Sendable () -> Answer?) async {
        let stamp = Stamp(change: model.store.lastChange()?.int64Value, undone: model.state.canRedo,
                          minute: Int(model.now.timeIntervalSince1970 / 60), zone: TimeZone.current.identifier)
        let unlocked = model.state.unlocked
        if let old = kept[what], old.stamp == stamp, old.unlocked == unlocked { return }
        reads += 1
        let order = reads
        let answer = await _Concurrency.Task.detached(priority: .userInitiated, operation: ask).value
        // Private may have locked, or a newer question may have been answered, in the meantime.
        guard let answer, model.state.unlocked == unlocked, order > (kept[what]?.order ?? 0) else { return }
        if kept[what] == nil, kept.count >= 12, let oldest = kept.filter({ $0.key != "quickLogs" }).min(by: { $0.value.order < $1.value.order }) { kept[oldest.key] = nil }
        kept[what] = Kept(stamp: stamp, unlocked: unlocked, order: order, answer: answer)
    }
    func forget() { kept = [:] }
}

extension Planner {
    /// The goals as they were last read, or nil before the first time.
    var goals: [Goal]? { book.last("goals", unlocked: state.unlocked) }
    func readGoals() async {
        let reader = ProgressReader(store: store)
        await book.read("goals", self) { reader.goals() }
    }
    func progress(_ request: ProgressRequest) -> ProgressAnswer? { book.last(request.key, unlocked: state.unlocked) }
    func readProgress(_ request: ProgressRequest) async {
        let reader = ProgressReader(store: store)
        await book.read(request.key, self) { reader.progress(request) }
    }
}
private extension ProgressRequest {
    var key: String { "\(self)" }
}
