import SwiftUI

/// 06 Tags: opened from the Lists ••• menu. Tags with counts; rename, delete (delete removes only the links).
struct TagsScreen: View {
    @Environment(Planner.self) var model
    @State private var renaming: TagSummary?
    @State private var newName = ""
    /// Why unlocking failed, shown when the rename alert comes back with the typed name.
    @State private var lockMessage: String?

    struct TagSummary: Identifiable {
        let name: String
        let count: Int
        var id: String { name.lowercased() }
    }

    /// Tags are matched without case, as renameTag/deleteTag do in the store.
    /// Tasks in locked Private lists are left out until unlocked; deleted tasks never count.
    private var tags: [TagSummary] {
        let hidden = Set(model.state.lists.filter { $0.isPrivate && !model.state.unlocked }.map(\.id))
        var names: [String: String] = [:]
        var counts: [String: Int] = [:]
        for task in model.state.tasks where task.deletedAt == nil && !hidden.contains(task.listId ?? "") {
            for tag in Set(task.tags.map { $0.lowercased() }) {
                counts[tag, default: 0] += 1
                if names[tag] == nil { names[tag] = task.tags.first { $0.lowercased() == tag } }
            }
        }
        return counts.map { TagSummary(name: names[$0.key] ?? $0.key, count: $0.value) }
            .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    }

    var body: some View {
        let tags = tags
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                PageHeader(back: "Lists", title: "Tags")
                if tags.isEmpty {
                    VStack(spacing: 14) {
                        Image(systemName: "tag").font(.system(size: 28)).frame(width: 68, height: 68)
                            .foregroundStyle(Color.blueInk).background(Color.wash, in: Circle())
                        Text("No tags yet").font(.head(24))
                        Text("Add tags to a task in Quick capture or Task details.")
                            .font(.bodyText()).foregroundStyle(Color.muted).multilineTextAlignment(.center)
                    }.frame(maxWidth: .infinity).padding(24).surface()
                } else {
                    Text("Tags · \(tags.count)").sectionLabel()
                    VStack(spacing: 0) {
                        ForEach(tags) { tag in
                            if tag.id != tags.first?.id { Divider() }
                            row(tag)
                        }
                    }.surface()
                    Label("Deleting a tag removes it from its tasks. The tasks stay.", systemImage: "info.circle")
                        .font(.bodyText(14)).foregroundStyle(Color.muted)
                }
                if !model.state.unlocked && model.state.lists.contains(where: { $0.isPrivate && $0.deletedAt == nil }) {
                    HStack {
                        Image(systemName: "lock")
                        Text("Tags in private lists are hidden")
                        Spacer()
                        Button("Unlock") { Task { await model.unlock() } }.foregroundStyle(Color.blueInk).frame(minHeight: 44)
                    }.font(.bodyText(14)).foregroundStyle(Color.muted)
                }
            }.padding(20)
        }
        .background(Color.paper)
        .alert("Rename tag", isPresented: Binding(get: { renaming != nil }, set: { if !$0 { renaming = nil } })) {
            TextField("Tag name", text: $newName)
                .textInputAutocapitalization(.never).autocorrectionDisabled()
            Button("Cancel", role: .cancel) { renaming = nil }
            Button("Rename") { rename() }
        } message: {
            Text(lockMessage ?? "Every task tagged “\(renaming?.name ?? "")” gets the new name.")
        }
    }

    private func row(_ tag: TagSummary) -> some View {
        HStack(spacing: 12) {
            Image(systemName: "number").font(.system(size: 15, weight: .semibold)).foregroundStyle(Color.blueInk)
                .frame(width: 28, height: 28).background(Color.wash, in: RoundedRectangle(cornerRadius: 6))
            VStack(alignment: .leading, spacing: 4) {
                Text(tag.name).font(.bodyText(16, bold: true))
                Text(tag.count == 1 ? "1 task" : "\(tag.count) tasks").font(.bodyText(13)).foregroundStyle(Color.muted)
            }
            Spacer()
            Menu {
                actions(tag)
            } label: {
                Image(systemName: "ellipsis").foregroundStyle(Color.ink).frame(width: 44, height: 44)
            }.accessibilityLabel("Tag menu, \(tag.name)")
        }
        .padding(.leading, 16).padding(.trailing, 6).frame(minHeight: 64)
        .contentShape(Rectangle())
        .contextMenu { actions(tag) }
        .accessibilityElement(children: .contain)
    }

    @ViewBuilder private func actions(_ tag: TagSummary) -> some View {
        Button { newName = tag.name; lockMessage = nil; renaming = tag } label: { Label("Rename", systemImage: "pencil") }
        Button(role: .destructive) {
            Task { await model.sendUnlocking("deleteTag", ["name": tag.name], toast: "Tag deleted") }
        } label: { Label("Delete tag", systemImage: "trash") }
    }

    private func rename() {
        guard let tag = renaming else { return }
        renaming = nil
        let name = newName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty, name != tag.name else { return }
        Task {
            if await model.sendUnlocking("renameTag", ["name": tag.name, "newName": name], toast: "Tag renamed") || model.state.unlocked { return }
            // Unlocking failed or was canceled: ask again with what was typed.
            guard model.error == nil || model.error == model.lock.message else { return }
            lockMessage = model.error
            model.error = nil
            renaming = tag
        }
    }
}
