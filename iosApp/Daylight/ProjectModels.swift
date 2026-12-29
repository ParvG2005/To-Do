import SwiftUI
import DaylightShared

// MARK: What the shared core answers

/// A project, or one branch of it, with its steps in order at every level.
struct ProjectView: Decodable, Sendable {
    struct Name: Decodable, Sendable { let id, title: String }
    struct Row: Decodable, Sendable, Identifiable, Equatable { let id, parentId: String; let depth, steps: Int; let done: Bool }
    let id: String
    let path: [Name]
    let rows: [Row]
    /// How many finished steps are left out.
    let hidden: Int
}
/// The steps that are folded away, kept on this phone as ids only: "/id" in a list, "project/id" on the page of a project.
enum Folds {
    static let key = "outline.folded"
    private static var all: Set<String> { Set(UserDefaults.standard.stringArray(forKey: key) ?? []) }
    static func read(_ project: String = "") -> Set<String> {
        Set(all.filter { $0.hasPrefix(project + "/") }.map { String($0.dropFirst(project.count + 1)) })
    }
    static func keep(_ ids: Set<String>, was: Set<String>, project: String = "") {
        guard ids != was else { return }
        func keys(_ ids: Set<String>) -> [String] { ids.map { project + "/" + $0 } }
        UserDefaults.standard.set(all.subtracting(keys(was.subtracting(ids))).union(keys(ids.subtracting(was))).sorted(), forKey: key)
    }
}
/// How the person left one project.
@Observable @MainActor final class ProjectPlace {
    @ObservationIgnored private let id: String
    var folded: Set<String> { didSet { Folds.keep(folded, was: oldValue, project: id) } }
    init(_ id: String) { self.id = id; folded = Folds.read(id) }
    var hide = false
    /// The row at the top of the page.
    var row: String?
    func folds(_ rows: [ProjectView.Row]) -> Set<String> {
        Set(zip(rows, rows.dropFirst()).filter { $0.id == $1.parentId }.map(\.0.id))
    }
    func shown(_ rows: [ProjectView.Row]) -> [ProjectView.Row] {
        var under = Int.max
        return rows.filter { row in
            guard row.depth <= under else { return false }
            under = folded.contains(row.id) ? row.depth : .max
            return true
        }
    }
}
/// Where a dragged step would land.
struct StepAim: Equatable {
    let on, `where`: String
    /// The middle of a row is inside it, an edge is beside it. `rows` are the ones on screen. A step never goes to one of its own.
    static func at(_ y: CGFloat, height: CGFloat, dragged id: String, on target: String, _ rows: [ProjectView.Row]) -> StepAim? {
        guard let to = rows.firstIndex(where: { $0.id == target }), target != id else { return nil }
        if let from = rows.firstIndex(where: { $0.id == id }), to > from, !rows[(from + 1)...to].contains(where: { $0.depth <= rows[from].depth }) { return nil }
        if y > height * 0.3, y < height * 0.7 { return StepAim(on: target, where: "into") }
        if y <= height * 0.3 { return StepAim(on: target, where: "before") }
        // Under an open branch comes its first step.
        if to + 1 < rows.count, rows[to + 1].parentId == target, rows[to + 1].id != id { return StepAim(on: rows[to + 1].id, where: "before") }
        return StepAim(on: target, where: "after")
    }
}
extension Planner {
    /// The tasks a step is in, outermost first.
    func parents(_ id: String) -> [Item] {
        var found = [Item](), next = tasksById[id]?.parentId
        while let id = next, let item = tasksById[id] { found.insert(item, at: 0); next = item.parentId }
        return found
    }
    func place(_ id: String) -> ProjectPlace {
        if let place = projects[id] { return place }
        let place = ProjectPlace(id)
        projects[id] = place
        return place
    }
    private static func key(_ id: String, _ hide: Bool) -> String { "project/\(id)/\(hide)" }
    /// The project as it was last read. While finished steps come or go, the other view of it stays.
    func project(_ id: String) -> ProjectView? {
        let hide = place(id).hide
        return book.last(Self.key(id, hide), unlocked: state.unlocked) ?? book.last(Self.key(id, !hide), unlocked: state.unlocked)
    }
    func readProject(_ id: String) async {
        let reader = ProgressReader(store: store), hide = place(id).hide
        await book.read(Self.key(id, hide), self) {
            struct Reply: Decodable { let project: ProjectView }
            return (try? JSONDecoder().decode(Reply.self, from: Data(reader.store.project(id: id, hideDone: hide).utf8)))?.project
        }
    }
    func moveStep(_ id: String, _ where: String, _ target: String? = nil) {
        struct Move: Encodable { let ids: [String]; let `where`: String; let target: String? }
        guard let data = try? JSONEncoder().encode(Move(ids: [id], where: `where`, target: target)) else { return }
        save("Step moved") { $0.moveSteps(move: String(decoding: data, as: UTF8.self)) }
    }
    /// Where a step can go in one tap. `beside` are the steps next to it, as they are shown.
    func places(_ id: String, beside: [String]) -> [RowAction] {
        guard let at = beside.firstIndex(of: id), let parent = tasksById[id]?.parentId.flatMap({ tasksById[$0] }) else { return [] }
        /// One place on from where it is now: a second quick move can come before the page shows the first.
        func step(_ by: Int) {
            let now = beside.compactMap { self.tasksById[$0] }.filter { $0.parentId == self.tasksById[id]?.parentId }.sorted { $0.order < $1.order }.map(\.id)
            guard let at = now.firstIndex(of: id), now.indices.contains(at + by) else { return }
            moveStep(id, by < 0 ? "before" : "after", now[at + by])
        }
        var all = [RowAction]()
        if at > 0 { all.append(RowAction(title: "Move up", icon: "arrow.up") { step(-1) }) }
        if at + 1 < beside.count { all.append(RowAction(title: "Move down", icon: "arrow.down") { step(1) }) }
        if at > 0, let before = tasksById[beside[at - 1]] {
            all.append(RowAction(title: "Move into “\(before.title)”", icon: "increase.indent") { self.moveStep(id, "into", before.id) })
        }
        all.append(RowAction(title: "Move out of “\(parent.title)”", icon: "decrease.indent") { self.moveStep(id, "out") })
        return all
    }
    /// Goes back to a page that is open below this one, or opens it.
    func show(_ page: Page) {
        if let at = path.lastIndex(of: page) { path = Array(path[...at]) } else { path.append(page) }
    }
}
