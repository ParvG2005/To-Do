import SwiftUI

/// What can be done with a Smart List, from its row and from its page.
private struct SmartOptions: View {
    @Environment(Planner.self) private var model
    let list: SmartList
    let rename: () -> Void
    var gone: () -> Void = {}
    var body: some View {
        Button(list.pinned ? "Unpin" : "Pin", systemImage: list.pinned ? "pin.slash" : "pin") { model.pin(list) }
        Button("Rename", systemImage: "character.cursor.ibeam", action: rename)
        Button("Change filter", systemImage: "line.3.horizontal.decrease") { model.path.append(.smartFilter(list.id)) }
        Button("Delete", systemImage: "trash", role: .destructive) { if model.deleteSmart(list.id) { gone() } }
    }
}
private struct SmartRename: ViewModifier {
    @Environment(Planner.self) private var model
    @Binding var list: SmartList?
    @State private var name = ""
    func body(content: Content) -> some View {
        content.alert("Rename Smart List", isPresented: Binding(get: { list != nil }, set: { if !$0 { list = nil } }), presenting: list) { list in
            TextField("Name", text: $name)
            Button("Rename") { _ = model.rename(list, to: name) }.disabled(name.clean.isEmpty)
            Button("Cancel", role: .cancel) {}
        }.onChange(of: list) { if let list { name = list.name } }
            .onChange(of: model.state.unlocked) { if !model.state.unlocked { list = nil } }
    }
}

/// The saved filters on Lists, pinned ones first, each with how many tasks are in it now.
struct SmartLists: View {
    @Environment(Planner.self) private var model
    @State private var renaming: SmartList?
    @State private var over: String?
    var body: some View {
        let all = model.smartLists ?? []
        VStack(alignment: .leading, spacing: 18) {
            if !all.isEmpty {
                Text("Smart Lists · \(all.count)").sectionLabel()
                VStack(spacing: 0) {
                    ForEach(Array(all.enumerated()), id: \.element.id) { index, list in
                        if index > 0 { Divider() }
                        row(list, index, all)
                    }
                }.clipShape(RoundedRectangle(cornerRadius: 12)).surface()
            }
        }
        .task(id: model.changes) { await model.readSmartLists() }
        .modifier(SmartRename(list: $renaming))
    }
    private func row(_ list: SmartList, _ index: Int, _ all: [SmartList]) -> some View {
        func near(_ to: Int) -> Bool { all.indices.contains(to) && all[to].pinned == list.pinned }
        let words = model.words(list.filter)
        return HStack(spacing: 0) {
            Button { model.path.append(.smart(list.id)) } label: {
                HStack(spacing: 12) {
                    Image(systemName: list.pinned ? "pin.fill" : "line.3.horizontal.decrease").iconFont(16).foregroundStyle(Color.muted).frame(width: 28).accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(list.name).font(.bodyText(16, bold: true)).foregroundStyle(Color.ink)
                        LengthText(words).font(.bodyText(13)).foregroundStyle(Color.muted)
                    }.multilineTextAlignment(.leading)
                    Spacer(minLength: 8)
                    Text(String(list.count)).font(.type(.labelLg)).monospacedDigit().foregroundStyle(Color.muted).accessibilityLabel(counted(list.count, "task"))
                }.padding(.leading, 14).padding(.vertical, 10).frame(maxWidth: .infinity, minHeight: 60, alignment: .leading).contentShape(Rectangle())
            }.buttonStyle(.plain).accessibilityElement(children: .combine).accessibilityValue(list.pinned ? "Pinned" : "")
            Menu {
                SmartOptions(list: list) { renaming = list }
                if near(index - 1) { Button("Move up", systemImage: "arrow.up") { model.moveSmart(list.id, to: index - 1) } }
                if near(index + 1) { Button("Move down", systemImage: "arrow.down") { model.moveSmart(list.id, to: index + 1) } }
            } label: { Image(systemName: "ellipsis").foregroundStyle(Color.muted).frame(width: 44, height: 44).contentShape(Rectangle()) }
                .accessibilityLabel("Options for \(list.name)")
        }.background(over == list.id ? Color.wash : Color.sheet)
            .draggable("smart:" + list.id)
            .dropDestination(for: String.self) { values, _ in
                guard let raw = values.first, raw.hasPrefix("smart:") else { return false }
                model.moveSmart(String(raw.dropFirst(6)), to: index)
                return true
            } isTargeted: { over = $0 ? list.id : over == list.id ? nil : over }
    }
}

/// The tasks that fit a saved filter now.
struct SmartListScreen: View {
    @Environment(Planner.self) private var model
    @Environment(\.dismiss) private var dismiss
    let id: String
    @State private var desk = SearchDesk()
    @State private var renaming: SmartList?
    var body: some View {
        let list = model.smartLists?.first { $0.id == id }
        VStack(spacing: 0) {
            if model.selecting { SelectionHeader(items: (desk.results(model)?.tasks ?? []).compactMap { model.tasksById[$0.id] }).padding(.horizontal, 20) }
            else {
                HStack {
                    NavBack(title: "Back")
                    Spacer()
                    if let list {
                        Menu { SmartOptions(list: list, rename: { renaming = list }, gone: { dismiss() }) } label: { Image(systemName: "ellipsis").frame(width: 44, height: 44) }
                            .accessibilityLabel("Smart List menu")
                    }
                }.foregroundStyle(Color.blueInk).padding(.horizontal, 20)
            }
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 0) {
                    if let list {
                        Text(list.name).font(.head(28)).tracking(-0.4).accessibilityAddTraits(.isHeader)
                        LengthText(model.words(list.filter)).font(.bodyText(14)).foregroundStyle(Color.muted).padding(.top, 4)
                        SearchFindings(desk: desk, onlyTasks: true)
                    } else if model.smartLists != nil { Text("This Smart List isn’t available.").foregroundStyle(Color.muted) }
                    OrbClearance()
                }.padding(.horizontal, 20).padding(.top, 4)
            }
        }.foregroundStyle(Color.ink).background(Color.paper)
            .background { SearchWork(desk: desk) }
            .onChange(of: list?.filter, initial: true) { if let filter = list?.filter { desk.filter = filter } }
            .task(id: model.changes) { await model.readSmartLists() }
            .modifier(SmartRename(list: $renaming))
    }
}
/// Search again, with the filter of a Smart List to change.
struct SmartFilterScreen: View {
    @Environment(Planner.self) private var model
    let id: String
    var body: some View {
        if let list = model.smartLists?.first(where: { $0.id == id }) { SearchScreen(smart: list) }
        else {
            VStack(alignment: .leading) {
                NavBack(title: "Back").foregroundStyle(Color.blueInk)
                if model.smartLists != nil { Text("This Smart List isn’t available.").foregroundStyle(Color.muted) }
                Spacer()
            }.padding(.horizontal, 20).frame(maxWidth: .infinity, alignment: .leading).background(Color.paper)
                .task(id: model.changes) { await model.readSmartLists() }
        }
    }
}
