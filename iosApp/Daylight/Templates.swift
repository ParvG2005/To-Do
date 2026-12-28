import SwiftUI

/// The template library: the person's own templates first, then Daylight's in their categories.
struct TemplatesScreen: View {
    @Environment(Planner.self) private var model
    @State private var query = ""
    @State private var category: String?
    @State private var shelf: TemplateShelf?
    @State private var renaming: TemplateEntry?
    private struct Reading: Hashable { let query: String; let category: String?; let change: Int }

    var body: some View {
        // A shelf read before Private locked is replaced a moment later. Its Private rows go at once.
        let shown = shelf?.templates.filter { !$0.isPrivate || model.state.unlocked } ?? []
        ScrollViewReader { page in
            ScrollView {
                // All of it scrolls, so a phone on its side or large text still leaves room for the rows.
                VStack(alignment: .leading, spacing: 0) {
                    HStack(alignment: .bottom) {
                        PageHeader(back: model.backTitle, title: "Templates")
                        TemplateMaker()
                    }.padding(.horizontal, 20).padding(.bottom, 12).id("top")
                    search.padding(.horizontal, 20)
                    categories
                    LazyVStack(alignment: .leading, spacing: 10) {
                        if !query.clean.isEmpty {
                            // The best match comes first, so results are not split up and each names its category.
                            Text(shown.count == 1 ? "1 result" : "\(shown.count) results").sectionLabel()
                            group(shown, place: true)
                        } else {
                            ForEach(Self.sections(shown), id: \.name) { section in
                                Text("\(section.name) · \(section.entries.count)").sectionLabel().padding(.top, 8)
                                group(section.entries, place: false)
                            }
                        }
                        if shelf != nil, shown.isEmpty {
                            Text("No templates match “\(query.clean)”").foregroundStyle(Color.muted).padding(.vertical, 8)
                        }
                        if !model.state.unlocked && model.state.folders.contains(where: \.isPrivate) {
                            Button { Task { await model.unlock() } } label: {
                                Label("Unlock private templates", systemImage: "lock").frame(minHeight: 44)
                            }.foregroundStyle(Color.blueInk).padding(.top, 8)
                        }
                    }.padding(.horizontal, 20).padding(.bottom, 20)
                }
            }.scrollDismissesKeyboard(.immediately)
                .onChange(of: query) { page.scrollTo("top", anchor: .top) }
                .onChange(of: category) { page.scrollTo("top", anchor: .top) }
        }
        .background(Color.paper)
        .task(id: Reading(query: query, category: category, change: model.changes)) {
            let read = await model.shelf(query, category)
            guard !Task.isCancelled else { return }
            shelf = read
            // The last template of one's own can go while its category is open.
            if let category, read?.categories.contains(where: { $0.name == category }) == false { self.category = nil }
        }
        .onChange(of: model.state.unlocked) { if !model.state.unlocked { query = ""; renaming = nil } }
        .renameTemplate($renaming)
    }

    static func sections(_ entries: [TemplateEntry]) -> [(name: String, entries: [TemplateEntry])] {
        entries.map(\.category).distinct.map { name in (name, entries.filter { $0.category == name }) }
    }
    private var search: some View {
        HStack(spacing: 10) {
            Image(systemName: "magnifyingglass").foregroundStyle(Color.muted).accessibilityHidden(true)
            TextField("Search templates", text: $query, prompt: Text("Search templates").foregroundStyle(Color.muted))
                .submitLabel(.search).autocorrectionDisabled().textInputAutocapitalization(.never)
            if !query.isEmpty {
                Button { query = "" } label: {
                    Image(systemName: "xmark.circle.fill").iconFont(22).foregroundStyle(Color.muted.opacity(0.75)).frame(width: 44, height: 44)
                }.accessibilityLabel("Clear search")
            }
        }.padding(.leading, 16).frame(minHeight: 44).background(Color.tray, in: Capsule())
            .overlay(Capsule().strokeBorder(Color.line, lineWidth: 1).allowsHitTesting(false))
    }
    private var categories: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                chip("All", category == nil) { category = nil }
                ForEach(shelf?.categories ?? []) { item in
                    chip(item.name, category == item.name) { category = category == item.name ? nil : item.name }
                }
            }.padding(.horizontal, 20)
        }.padding(.vertical, 6)
    }
    private func chip(_ name: String, _ on: Bool, _ action: @escaping () -> Void) -> some View {
        Button(action: action) { Text(name).chip(active: on).frame(minHeight: 44).contentShape(Rectangle()) }
            .accessibilityAddTraits(on ? .isSelected : [])
    }
    private func group(_ entries: [TemplateEntry], place: Bool) -> some View {
        LazyVStack(spacing: 0) {
            ForEach(entries) { entry in
                TemplateLine(entry: entry, place: place) { renaming = entry }
                    .rowSurface(first: entry.id == entries.first?.id, last: entry.id == entries.last?.id)
            }
        }
    }
}

private struct TemplateLine: View {
    @Environment(Planner.self) private var model
    let entry: TemplateEntry
    let place: Bool
    let rename: () -> Void
    var body: some View {
        Button { model.path.append(.template(entry.id)) } label: {
            HStack(spacing: 14) {
                Image(systemName: entry.symbol).iconFont(18).foregroundStyle(Color.muted).frame(width: 28).accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text(entry.name).font(.type(.titleMd)).foregroundStyle(Color.ink)
                    Text(entry.facts(place: place)).font(.type(.bodySm)).foregroundStyle(Color.muted)
                    if entry.customised { ChangedMark() }
                }.multilineTextAlignment(.leading)
                Spacer(minLength: 0)
                if entry.isPrivate { Image(systemName: "lock").foregroundStyle(Color.muted).accessibilityLabel("Private") }
                Image(systemName: "chevron.right").iconFont(13, weight: .semibold).foregroundStyle(Color.muted).accessibilityHidden(true)
            }.padding(.horizontal, 14).padding(.vertical, 9).frame(minHeight: 60).contentShape(Rectangle())
        }.buttonStyle(.plain).contextMenu { TemplateOptions(entry: entry, rename: rename) }
    }
}
struct ChangedMark: View {
    var body: some View { Label("Changed by you", systemImage: "pencil").labelStyle(TightLabel()).font(.type(.bodySm)).foregroundStyle(Color.blueInk) }
}
/// An icon that stays beside the first line of its text.
struct TightLabel: LabelStyle {
    func makeBody(configuration: Configuration) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 5) { configuration.icon.accessibilityHidden(true); configuration.title }
    }
}
/// What can be done with a template besides adding it.
struct TemplateOptions: View {
    @Environment(Planner.self) private var model
    let entry: TemplateEntry
    let rename: () -> Void
    var body: some View {
        Button("Edit", systemImage: "pencil") { model.modal = .editTemplate(entry.id) }
        Button("Rename", systemImage: "character.cursor.ibeam", action: rename)
        Button("Duplicate", systemImage: "plus.square.on.square") { model.duplicate(entry) }
        if entry.customised { Button("Reset to original", systemImage: "arrow.counterclockwise") { model.reset(entry) } }
        if !entry.builtIn { Button("Delete", systemImage: "trash", role: .destructive) { model.delete(entry) } }
    }
}
extension View {
    func renameTemplate(_ entry: Binding<TemplateEntry?>) -> some View { modifier(TemplateRename(entry: entry)) }
    /// One row of a rounded group whose rows load as they scroll into view. Its edge is the line between rows.
    func rowSurface(first: Bool, last: Bool) -> some View {
        let top: CGFloat = first ? 12 : 0, bottom: CGFloat = last ? 12 : 0
        let shape = UnevenRoundedRectangle(topLeadingRadius: top, bottomLeadingRadius: bottom, bottomTrailingRadius: bottom, topTrailingRadius: top)
        return background(Color.sheet, in: shape).overlay(shape.stroke(Color.line, lineWidth: 0.7).allowsHitTesting(false))
    }
}
private struct TemplateRename: ViewModifier {
    @Environment(Planner.self) private var model
    @Binding var entry: TemplateEntry?
    @State private var name = ""
    func body(content: Content) -> some View {
        content.alert("Rename template", isPresented: Binding(get: { entry != nil }, set: { if !$0 { entry = nil } }), presenting: entry) { entry in
            TextField("Template name", text: $name)
            Button("Rename") { model.rename(entry, to: name.clean) }.disabled(name.clean.isEmpty)
            Button("Cancel", role: .cancel) {}
        }.onChange(of: entry) { if let entry { name = entry.name } }
    }
}

/// A new template, empty or from something that exists.
private struct TemplateMaker: View {
    @Environment(Planner.self) private var model
    var body: some View {
        Menu {
            Button("Start empty", systemImage: "square.and.pencil") { model.modal = .editTemplate("") }
            Button("From a task", systemImage: "checkmark.circle") { model.modal = .pickTemplate(lists: false) }
            Button("From a list", systemImage: "list.bullet") { model.modal = .pickTemplate(lists: true) }
        } label: { Image(systemName: "plus").foregroundStyle(.white).frame(width: 44, height: 44).background(Color.action, in: Circle()) }
            .accessibilityLabel("New template")
    }
}
struct TemplateSourcePicker: View {
    @Environment(Planner.self) private var model
    @Environment(\.dismiss) private var dismiss
    let lists: Bool
    @State private var query = ""
    var body: some View {
        let found = model.templateSources(lists: lists, query)
        NavigationStack {
            List {
                if found.isEmpty {
                    Text(!query.clean.isEmpty ? "Nothing matches" : lists ? "No lists yet" : "No tasks yet").foregroundStyle(Color.muted)
                }
                ForEach(found) { source in
                    Button {
                        if lists ? model.listToTemplate(source.id) : model.taskToTemplate(source.id) { dismiss() }
                    } label: {
                        VStack(alignment: .leading) {
                            Text(source.name).foregroundStyle(Color.ink)
                            if !source.place.isEmpty { Text(source.place).font(.type(.bodySm)).foregroundStyle(Color.muted) }
                        }.multilineTextAlignment(.leading)
                    }
                }
            }.searchable(text: $query, prompt: lists ? "Search lists" : "Search tasks")
                .navigationTitle(lists ? "Save a list as a template" : "Save a task as a template").navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
    }
}
