import Foundation
import DaylightShared

/// What to look for. The shared core keeps the same shape for a Smart List.
struct SearchFilter: Codable, Hashable, Sendable {
    static let inbox = "inbox"
    var query = ""
    var listId, tag, priority, status: String?
    /// Days as "2026-12-28". `days` counts from today instead, so a saved filter moves along.
    var start, end: String?
    var days: Int?
    var estimated: Bool?
    var minutes: Int?
    /// It finds nothing by itself.
    var isEmpty: Bool { query.clean.isEmpty && !narrows }
    /// More than words was asked for.
    var narrows: Bool { self != SearchFilter(query: query) }

    init(query: String = "", listId: String? = nil, tag: String? = nil, priority: String? = nil, status: String? = nil,
         start: String? = nil, end: String? = nil, days: Int? = nil, estimated: Bool? = nil, minutes: Int? = nil) {
        self.query = query; self.listId = listId; self.tag = tag; self.priority = priority; self.status = status
        self.start = start; self.end = end; self.days = days; self.estimated = estimated; self.minutes = minutes
    }
    /// The core leaves out what isn't set.
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        query = try c.decodeIfPresent(String.self, forKey: .query) ?? ""
        listId = try c.decodeIfPresent(String.self, forKey: .listId)
        tag = try c.decodeIfPresent(String.self, forKey: .tag)
        priority = try c.decodeIfPresent(String.self, forKey: .priority)
        status = try c.decodeIfPresent(String.self, forKey: .status)
        start = try c.decodeIfPresent(String.self, forKey: .start)
        end = try c.decodeIfPresent(String.self, forKey: .end)
        days = try c.decodeIfPresent(Int.self, forKey: .days)
        estimated = try c.decodeIfPresent(Bool.self, forKey: .estimated)
        minutes = try c.decodeIfPresent(Int.self, forKey: .minutes)
    }
}
/// A task that was found, and the tasks it is in, outermost first.
struct SearchHit: Decodable, Sendable, Identifiable { let id: String; let parents: [String] }
struct SearchResults: Decodable, Sendable {
    struct Named: Decodable, Sendable, Identifiable { let id, name: String }
    var tasks = [SearchHit]()
    /// Ready tasks nobody said the length of, when free time was asked for.
    var unestimated = [SearchHit]()
    var lists = [String](), tags = [String](), trackers = [String]()
    var templates = [Named]()
    var count: Int { tasks.count + unestimated.count + lists.count + tags.count + trackers.count + templates.count }
}
struct RecentItem: Decodable, Sendable, Identifiable, Equatable {
    let kind, id, name: String
    var key: String { kind + "/" + id }
}
struct SmartList: Decodable, Sendable, Identifiable, Equatable {
    let id, name: String
    let filter: SearchFilter
    let pinned: Bool
    let count: Int
}
private func text(_ value: some Encodable) -> String { (try? JSONEncoder().encode(value)).map { String(decoding: $0, as: UTF8.self) } ?? "" }

/// Answers one search at a time, away from the main thread, so quick typing never fills the processor.
private actor SearchLane {
    static let shared = SearchLane()
    func find(_ filter: SearchFilter, in reader: ProgressReader) -> SearchResults? {
        struct Reply: Decodable { let results: SearchResults }
        guard !_Concurrency.Task.isCancelled else { return nil }
        return (try? JSONDecoder().decode(Reply.self, from: Data(reader.store.search(filter: text(filter)).utf8)))?.results
    }
}
/// One search: what is asked now, and the last answer, which stays until the next one is there.
@Observable @MainActor final class SearchDesk {
    struct Answer { let filter: SearchFilter; let unlocked: Bool; let results: SearchResults }
    var filter: SearchFilter { didSet { if blank != filter.isEmpty { blank = filter.isEmpty } } }
    /// Nothing is asked. Apart from `filter`, so the rows don't follow every letter.
    private(set) var blank: Bool
    private(set) var answer: Answer?
    @ObservationIgnored private var asked = 0
    /// The keyboard comes by itself once. The field is made anew after a selection, and would ask again.
    @ObservationIgnored var tookFocus = false
    init(_ filter: SearchFilter = SearchFilter()) { self.filter = filter; blank = filter.isEmpty }

    /// An answer read with Private open is never shown once it is locked.
    func results(_ model: Planner) -> SearchResults? { answer.flatMap { $0.unlocked == model.state.unlocked ? $0.results : nil } }
    func find(_ filter: SearchFilter, _ model: Planner) async {
        asked += 1
        let order = asked, unlocked = model.state.unlocked
        guard !filter.isEmpty else { answer = nil; return }
        // While there is something to read, a word is waited for rather than every letter.
        if answer != nil { try? await _Concurrency.Task.sleep(for: .milliseconds(60)) }
        guard order == asked, !_Concurrency.Task.isCancelled else { return }
        let found = await SearchLane.shared.find(filter, in: ProgressReader(store: model.store))
        guard let found, order == asked, model.state.unlocked == unlocked else { return }
        answer = Answer(filter: filter, unlocked: unlocked, results: found)
    }
}

extension Planner {
    // MARK: Words

    static let statuses = [("open", "Open"), ("done", "Done"), ("blocked", "Blocked"), ("ready", "Ready"), ("overdue", "Overdue"), ("unplanned", "Unplanned")]
    static func nextDays(_ n: Int) -> String { n == 1 ? "Today" : "Next \(n) days" }
    func listName(_ id: String?) -> String { id == nil || id == SearchFilter.inbox ? "Inbox" : state.folder(id)?.name ?? "Private list" }
    static func dates(_ filter: SearchFilter) -> String? {
        switch (filter.days, filter.start, filter.end) {
        case let (days?, _, _): nextDays(days)
        case let (_, start?, end?): span(start, end)
        case let (_, start?, nil): "From " + start.shortDay
        case let (_, nil, end?): "Until " + end.shortDay
        default: nil
        }
    }
    static func length(_ filter: SearchFilter) -> String? {
        filter.minutes.map { $0.durationLabel + " available" } ?? filter.estimated.map { $0 ? "Length is set" : "No length yet" }
    }
    /// The filter in one line: "“mock” · High priority · Next 7 days".
    func words(_ filter: SearchFilter) -> String {
        let status = Self.statuses.first { $0.0 == filter.status }?.1
        let priority = filter.priority.map { $0 == "none" ? "No priority" : $0.capitalized + " priority" }
        return [filter.query.clean.isEmpty ? nil : "“\(filter.query.clean)”", status, filter.listId.map(listName), filter.tag.map { "#" + $0 },
                Self.dates(filter), priority, Self.length(filter)].compactMap(\.self).joined(separator: " · ")
    }
    /// Where a task is: "Placement › Interviews › Company round".
    func way(_ hit: SearchHit) -> String {
        ([listName(tasksById[hit.id]?.listId)] + hit.parents.compactMap { tasksById[$0]?.title }).joined(separator: " › ")
    }

    // MARK: What was opened last

    func readRecent() async -> [RecentItem] {
        struct Reply: Decodable { let recent: [RecentItem] }
        let reader = ProgressReader(store: store)
        return await _Concurrency.Task.detached(priority: .userInitiated) {
            (try? JSONDecoder().decode(Reply.self, from: Data(reader.store.recentSearches().utf8)))?.recent ?? []
        }.value
    }
    /// Kept on this phone. The core keeps nothing about something Private.
    func remember(_ kind: String, _ id: String, _ query: String) async {
        let reader = ProgressReader(store: store), item = text(["kind": kind, "id": id, "query": query.clean])
        await _Concurrency.Task.detached(priority: .userInitiated) { _ = reader.store.rememberSearch(item: item) }.value
    }
    func forgetRecent() { _ = store.clearRecentSearches() }

    // MARK: Changes

    /// One change with one Undo, however many tasks there are.
    @discardableResult func setPriority(_ ids: [String], _ priority: String) -> Bool {
        struct Edit: Encodable { let ids: [String]; let priority: String }
        guard save(counted(ids.count, "task") + " changed", { $0.editTasks(edits: text(Edit(ids: ids, priority: priority))) }) != nil else { return false }
        deselect()
        return true
    }
    @discardableResult func setLength(_ id: String, _ minutes: Int?) -> Bool {
        save(minutes.map { "Length set to " + $0.durationLabel } ?? "Length removed") {
            $0.setEstimate(id: id, minutes: minutes.map { KotlinInt(int: Int32($0)) })
        } != nil
    }

    // MARK: Smart Lists

    /// The saved filters, pinned ones first, or nil before they were read.
    var smartLists: [SmartList]? { book.last("smartLists", unlocked: state.unlocked) }
    func readSmartLists() async {
        let reader = ProgressReader(store: store)
        await book.read("smartLists", self) {
            struct Reply: Decodable { let smartLists: [SmartList] }
            let all = (try? JSONDecoder().decode(Reply.self, from: Data(reader.store.smartLists().utf8)))?.smartLists
            return all.map { $0.filter(\.pinned) + $0.filter { !$0.pinned } }
        }
    }
    private struct SmartSave: Encodable { var id, name: String?; var filter: SearchFilter? }
    func saveSmart(_ name: String, _ filter: SearchFilter) -> Bool {
        save("Smart List saved") { $0.saveSmartList(list: text(SmartSave(name: name.clean, filter: filter))) } != nil
    }
    func rename(_ list: SmartList, to name: String) -> Bool {
        save("Smart List renamed") { $0.saveSmartList(list: text(SmartSave(id: list.id, name: name.clean))) } != nil
    }
    func changeFilter(_ id: String, _ filter: SearchFilter) -> Bool {
        save("Filter changed") { $0.saveSmartList(list: text(SmartSave(id: id, filter: filter))) } != nil
    }
    func pin(_ list: SmartList) { save(list.pinned ? "Smart List unpinned" : "Smart List pinned") { $0.pinSmartList(id: list.id, pinned: !list.pinned) } }
    func deleteSmart(_ id: String) -> Bool { save("Smart List deleted") { $0.deleteSmartList(id: id) } != nil }
    /// Moves it to this place in the list as shown. A pinned one stays among the pinned ones.
    func moveSmart(_ id: String, to: Int) {
        guard let all = smartLists, let list = all.first(where: { $0.id == id }), all.indices.contains(to), all[to].pinned == list.pinned, all[to].id != id else { return }
        // Only those it stands among, so the others keep their places for when one is unpinned.
        let group = all.filter { $0.pinned == list.pinned }.map(\.id)
        guard let place = group.firstIndex(of: all[to].id) else { return }
        var ids = group.filter { $0 != id }
        ids.insert(id, at: place)
        save("Smart Lists reordered") { $0.orderSmartLists(ids: text(ids)) }
    }
}

/// A length someone typed, or nil when it isn't between 1 minute and 24 hours.
func minutesTyped(_ text: String) -> Int? { Int(text.clean).flatMap { (1...1440).contains($0) ? $0 : nil } }

/// The words of a query, ready to look for.
func searchWords(_ query: String) -> [String] { query.split(whereSeparator: \.isWhitespace).map(String.init) }
extension String {
    private static let loose: String.CompareOptions = [.caseInsensitive, .diacriticInsensitive]
    func holds(_ word: String) -> Bool { range(of: word, options: Self.loose) != nil }
    /// Every place where one of `words` stands.
    func places(of words: [String]) -> [Range<String.Index>] {
        words.flatMap { word in
            var found = [Range<String.Index>](), from = startIndex
            while let place = range(of: word, options: Self.loose, range: from..<endIndex), !place.isEmpty { found.append(place); from = place.upperBound }
            return found
        }
    }
}
/// The part of a long text around the first word that was found.
func excerpt(_ text: String, _ words: [String]) -> String? {
    let line = text.replacing(/\s*\R+\s*/, with: " ")
    guard let at = line.places(of: words).map(\.lowerBound).min() else { return nil }
    let distance = line.distance(from: line.startIndex, to: at)
    guard distance > 40 else { return line }
    let near = line.index(at, offsetBy: -40)
    let from = line[near..<at].firstIndex(of: " ").map { line.index(after: $0) } ?? at
    return "…" + line[from...]
}
