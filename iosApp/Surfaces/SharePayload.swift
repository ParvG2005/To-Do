import Foundation
import DaylightShared

struct SharePayload: Equatable, Sendable {
    var text = ""
    var link: URL?
    mutating func add(text input: String) {
        let input = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !input.isEmpty else { return }
        if let url = URL(string: input), ["http","https"].contains(url.scheme?.lowercased() ?? ""), url.host != nil,
           !input.contains(where: { $0.isWhitespace }) { link = url }
        else if text.isEmpty { text = input }
    }
    var title: String { text.isEmpty ? link?.host ?? "" : text }

    struct Folder: Decodable, Identifiable {
        let id, name: String
        let isPrivate, archived: Bool
        let deletedAt: Int64?
    }
    struct Library: Decodable {
        let lists: [Folder]
        var choices: [Folder] { lists.filter { !$0.isPrivate && !$0.archived && $0.deletedAt == nil } }
    }
    struct Outcome: Decodable {
        let ok: Bool
        let error: String?
    }
    static func choices(_ store: DaylightStore) throws -> [Folder] {
        try JSONDecoder().decode(Library.self, from: Data(store.snapshot().utf8)).choices
    }
    func save(title: String, list: String?, store: DaylightStore) throws {
        if let list, try !Self.choices(store).contains(where: { $0.id == list }) {
            throw Failure(message: "That list is no longer available. Pick another list.")
        }
        let raw = store.parseInList(text: title, listId: list)
        guard let parsed = try JSONSerialization.jsonObject(with: Data(raw.utf8)) as? [String:Any],
              let name = parsed["title"] as? String, !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            throw Failure(message: "Enter a task title.")
        }
        var fields: [String:Any] = ["op":"createTask", "title":name, "notes":link?.absoluteString ?? ""]
        fields["listId"] = list
        for key in ["deadline","block","repeatRule","alerts"] {
            if let value = parsed[key], !(value is NSNull) {
                if key == "alerts", (value as? [Any])?.isEmpty == true { continue }
                fields[key] = value
            }
        }
        let data = try JSONSerialization.data(withJSONObject:fields)
        let reply = store.execute(command:String(decoding:data,as:UTF8.self))
        let result = try JSONDecoder().decode(Outcome.self, from:Data(reply.utf8))
        if !result.ok { throw Failure(message:result.error ?? "Couldn’t add this task.") }
    }
    struct Failure: LocalizedError {
        let message: String
        var errorDescription: String? { message }
    }
}
