import SwiftUI
import DaylightShared

/// What was asked for, before its length is chosen. `minutes` is a guess at it.
struct FocusStart: Equatable { let taskId: String; var occurrenceId, blockId: String?; var minutes: Int? }
/// A second session, which waits for the answer about the one that runs.
struct FocusSwitch: Equatable { let start: FocusStart; let minutes: Int?; let running: String }
/// One step of the task in Focus. `parts` are the steps with nothing below them that belong to it; `ready` of them are done.
struct FocusStep: Identifiable, Equatable {
    let id, title: String
    let depth: Int
    let done: Bool
    var ready, parts: Int
}

/// "Focused for 9m". Only whole minutes, as everywhere; less than one is told in seconds.
func measuredText(_ ms: Int64) -> String {
    if ms <= 0 { return "Nothing was measured" }
    return "Focused for " + (ms < 60_000 ? counted(max(1, Int(ms / 1000)), "second") : Int(ms / 60_000).durationLabel)
}

extension FocusSession {
    /// Milliseconds that were measured by then. It comes from the moments, so nothing drifts while the app sleeps.
    func measured(at date: Date) -> Int64 {
        guard isRunning, let from = countFrom else { return elapsed }
        // A tick can come a hair early.
        return min(max(0, Int64(date.timeIntervalSince(FocusSession.date(from)) * 1000) + 20), length ?? .max)
    }
    /// What a clock shows: the seconds left of a timer, or those of a stopwatch.
    func face(_ measured: Int64) -> String { clockText(length.map { $0 - measured + 999 } ?? measured) }
    func inWords(_ measured: Int64) -> String {
        let done = counted(Int(measured / 60_000), "minute") + " done"
        return length.map { "\(done), \(($0 - measured) / 60_000) left" } ?? done
    }
    /// Without what changes by itself, so only a real change is told.
    var mark: [String] { [id, state, title ?? "", String(done), String(length ?? 0), String((endsAt ?? countFrom ?? 0) / 2000)] }
}

extension Planner {
    func readSession() {
        let read = FocusSession.read(store)
        if session != read { session = read }
    }
    /// Asks how long, or opens the session when it is about this already.
    func focusOn(_ start: FocusStart) {
        if let session, !session.isOver, session.taskId == start.taskId, start.occurrenceId == nil || start.occurrenceId == session.occurrenceId { show(.focus) }
        else { modal = .focusStart(start) }
    }
    /// A repeating task is worked on for its next open date. Its steps, and those below them, are only themselves.
    func focusStart(_ item: Item) -> FocusStart {
        FocusStart(taskId: item.id, occurrenceId: item.repeatRule == nil ? nil : item.nextOccurrenceId, minutes: item.estimateMin)
    }
    func focusOn(_ item: Item) { focusOn(focusStart(item)) }
    /// Work that stands in the plan: its own date and block. The block says how long.
    func focusOn(_ event: PlanEvent) {
        let length = event.block.flatMap { $0.time != nil && (1...1440).contains($0.durationMin) ? $0.durationMin : nil }
        focusOn(FocusStart(taskId: event.taskId, occurrenceId: event.occurrenceId, blockId: event.block?.id, minutes: length ?? tasksById[event.taskId]?.estimateMin))
    }
    /// Without `minutes` it is a stopwatch. False when nothing was started; another session then asks first.
    @discardableResult
    func startFocus(_ start: FocusStart, _ minutes: Int?, replace: Bool = false) -> Bool {
        struct Request: Encodable { let taskId: String; let occurrenceId, blockId: String?; let minutes: Int?; let replace: Bool }
        struct Reply: Decodable { let ok: Bool; let error: String?; let running: FocusSession? }
        guard let data = try? JSONEncoder().encode(Request(taskId: start.taskId, occurrenceId: start.occurrenceId, blockId: start.blockId, minutes: minutes, replace: replace)),
              let reply = try? JSONDecoder().decode(Reply.self, from: Data(store.startFocus(request: String(decoding: data, as: UTF8.self)).utf8)) else { return false }
        modal = nil
        if let running = reply.running {
            switching = FocusSwitch(start: start, minutes: minutes, running: running.title.map { "“\($0)”" } ?? "a Private task")
            return false
        }
        if !reply.ok { error = reply.error; return false }
        switching = nil
        // The time of the other session is a change in the library.
        if replace { reload() } else { readSession() }
        show(.focus)
        return true
    }
    func changeFocus(_ call: (DaylightStore) -> String) {
        struct Reply: Decodable { let ok: Bool; let error: String? }
        if let reply = try? JSONDecoder().decode(Reply.self, from: Data(call(store).utf8)), !reply.ok { error = reply.error }
        readSession()
    }
    func extendFocus(_ minutes: Int) { changeFocus { $0.extendFocus(minutes: Int32(minutes)) } }
    func finishFocus() { if let session { finished(store.finishFocus(id: session.id)) } }
    /// Says what a finished session measured, with Undo when there is something to take back.
    func finished(_ answer: String) {
        struct Reply: Decodable { let measured: Int64? }
        let measured = (try? JSONDecoder().decode(Reply.self, from: Data(answer.utf8)))?.measured ?? 0
        save(measuredText(measured)) { _ in answer }
    }
    /// A button outside the app was used.
    func focusChanged(_ answer: String?) {
        if let answer { finished(answer) } else { readSession() }
    }
    /// Every step below a task, in order. For a date of a repeating task the ticks are those of that date.
    func focusSteps(_ session: FocusSession) -> [FocusStep] {
        guard let task = session.taskId, tasksById[task] != nil else { return [] }
        let ticked = session.occurrenceId.flatMap { store.occurrence(id: task, occurrenceId: $0) }.map { Set($0.completedSteps) }
        var rows = [FocusStep](), seen: Set<String> = [task]
        func add(_ id: String, _ depth: Int) {
            guard hasSteps(id) else { return }
            for step in state.children(id) where seen.insert(step.id).inserted {
                let at = rows.count, done = ticked?.contains(step.id) ?? step.done
                rows.append(FocusStep(id: step.id, title: step.title, depth: depth, done: done, ready: done ? 1 : 0, parts: 1))
                add(step.id, depth + 1)
                let inside = rows[(at + 1)...].filter { $0.depth == depth + 1 }
                if !inside.isEmpty { rows[at].ready = inside.reduce(0) { $0 + $1.ready }; rows[at].parts = inside.reduce(0) { $0 + $1.parts } }
            }
        }
        add(task, 0)
        return rows
    }
}
