import SwiftUI

struct TemplatesScreen: View {
    @Environment(Planner.self) private var model
    @State private var renaming: Recipe?
    @State private var name = ""

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 12) {
                PageHeader(back: model.backTitle, title: "Templates")
                    .overlay(alignment: .topTrailing) {
                        Button { model.modal = .pickTemplate } label: {
                            Label("New from task", systemImage: "plus")
                                .font(.bodyText(14, bold: true)).frame(minHeight: 44)
                        }
                        .foregroundStyle(Color.blueInk)
                        .disabled(model.state.visible.isEmpty)
                    }
                Text("Reusable tasks with their steps. Using one makes a fresh copy.")
                    .font(.bodyText(15)).foregroundStyle(Color.muted).padding(.bottom, 4)
                if model.state.templates.isEmpty {
                    if model.state.visible.isEmpty {
                        NoTasks(icon: "doc.on.doc", title: "No templates yet",
                                message: "A template is a task you reuse, steps included. Capture a task and add its steps, then choose Save as template from the task’s menu.",
                                button: "Capture a task") { model.capture() }.surface()
                    } else {
                        NoTasks(icon: "doc.on.doc", title: "No templates yet",
                                message: "Choose a task you repeat often. Its steps are saved with it, and using the template makes a fresh copy.",
                                button: "New from task") { model.modal = .pickTemplate }.surface()
                    }
                } else {
                    ForEach(model.state.templates) { recipe in
                        card(recipe)
                    }
                    Label("Save any task with its steps as a template from Task detail.", systemImage: "info.circle")
                        .font(.bodyText(14)).foregroundStyle(Color.muted)
                        .padding(14).frame(maxWidth: .infinity, alignment: .leading)
                        .background(Color.tray, in: RoundedRectangle(cornerRadius: 12))
                        .padding(.top, 8)
                }
                if !model.state.unlocked && model.state.folders.contains(where: \.isPrivate) {
                    Button {
                        Task { await model.unlock() }
                    } label: {
                        Label("Unlock private templates", systemImage: "lock").frame(minHeight: 44)
                    }
                }
            }.padding(.horizontal, 20).padding(.bottom, 20)
        }
        .background(Color.paper)
        .alert("Rename template", isPresented: Binding(get: { renaming != nil }, set: {
            if !$0 { renaming = nil }
        }), presenting: renaming) { template in
            TextField("Template name", text: $name)
            Button("Save") {
                model.send("renameTemplate", ["id": template.id, "name": name])
            }.disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            Button("Cancel", role: .cancel) {}
        }
    }

    private func card(_ recipe: Recipe) -> some View {
        let sections = recipe.sections ?? []
        let steps = max(0, recipe.count - 1)
        return VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .top, spacing: 12) {
                Image(systemName: "doc.on.doc").font(.system(size: 17)).foregroundStyle(Color.muted)
                    .frame(width: 40, height: 40)
                    .background(Color.tray, in: RoundedRectangle(cornerRadius: 10))
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 4) {
                    Text(recipe.name).font(.bodyText(18, bold: true))
                    Text(details(steps, sections.count)).font(.bodyText(13)).foregroundStyle(Color.muted)
                }
                Spacer(minLength: 0)
                Menu {
                    Button("Rename", systemImage: "pencil") {
                        name = recipe.name
                        renaming = recipe
                    }
                    Button("Delete template", systemImage: "trash", role: .destructive) {
                        model.send("deleteTemplate", ["id": recipe.id], toast: "Template deleted")
                    }
                } label: {
                    Image(systemName: "ellipsis").foregroundStyle(Color.muted)
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                }.accessibilityLabel("Manage \(recipe.name)")
            }
            if !sections.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(sections.indices, id: \.self) { index in
                            Text(sections[index]).font(.bodyText(12, bold: true))
                                .padding(.horizontal, 10).padding(.vertical, 5)
                                .background(Color.tray, in: Capsule())
                        }
                    }
                }.padding(.leading, 52)
            }
            Divider()
            HStack {
                Group {
                    if let used = recipe.lastUsedAt {
                        let date = Date(timeIntervalSince1970: Double(used) / 1000)
                        Text("Last used \(date.formatted(.dateTime.day().month(.abbreviated)))")
                    } else {
                        Text("Not used yet")
                    }
                }.font(.bodyText(13)).foregroundStyle(Color.muted)
                Spacer()
                Button { model.modal = .template(recipe) } label: {
                    Text("Use").font(.bodyText(14, bold: true)).foregroundStyle(.white)
                        .padding(.horizontal, 18).frame(minHeight: 36)
                        .background(Color.action, in: Capsule())
                        .frame(minHeight: 44).contentShape(Rectangle())
                }.accessibilityLabel("Use \(recipe.name)")
            }
        }
        .padding(.horizontal, 16).padding(.top, 16).padding(.bottom, 10)
        .surface()
    }

    private func details(_ steps: Int, _ sections: Int) -> String {
        let label = steps == 1 ? String(localized: "1 step") : String(localized: "\(steps) steps")
        if sections == 0 { return label }
        return sections == 1 ? String(localized: "\(label) · 1 section") :
            String(localized: "\(label) · \(sections) sections")
    }
}
