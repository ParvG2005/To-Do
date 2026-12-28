import SwiftUI

extension LibraryState {
    func dropIndex(for sourceID: String, onto targetID: String) -> Int? {
        let active = folders
        guard let source = active.first(where: { $0.id == sourceID }),
              !source.isPrivate || unlocked else { return nil }
        return active.filter { $0.isPrivate == source.isPrivate }.firstIndex { $0.id == targetID }
    }
}

extension Array where Element == Item {
    /// Open tasks first, completed ones grouped after them; each group keeps its manual order.
    var openFirst: [Item] { filter { !$0.done } + filter(\.done) }
}

struct FoldersScreen: View {
    @Environment(Planner.self) var model
    var body: some View {
        ScrollView {
            VStack(alignment:.leading,spacing:18) {
                TitleBar(words:"Lists") { Text("Lists").font(.head()).tracking(-0.6) } actions: {
                    Button { model.modal = .folder(nil) } label: { Image(systemName:"plus").foregroundStyle(.white).frame(width:44,height:44).background(Color.action,in:Circle()) }.accessibilityLabel("New list")
                    Menu {
                        HistoryButtons()
                        Button("Tags") { model.path.append(.tags) }
                        Button("Templates") { model.path.append(.templates) }
                        Button("Archived") { model.path.append(.archive) }
                        Button("Recently Deleted") { model.path.append(.trash) }
                        Button("Select tasks") { model.path.append(.search); Task { await Task.yield(); model.selecting = true } }.disabled(model.state.visible.isEmpty)
                    } label: { Image(systemName:"ellipsis").frame(width:44,height:44) }.accessibilityLabel("More")
                }
                Button { model.path.append(.search) } label: {
                    Label("Search tasks and notes",systemImage:"magnifyingglass").foregroundStyle(Color.muted)
                        .padding(.horizontal,16).frame(maxWidth:.infinity,minHeight:44,alignment:.leading).background(Color.tray,in:Capsule())
                }
                SmartLists()
                Text("Lists · \(model.state.folders.count)").sectionLabel()
                if model.state.folders.isEmpty {
                    NoTasks(icon:"checklist",title:"Your lists",message:"Keep related tasks together in a list.",button:"New list") { model.modal = .folder(nil) }.surface()
                } else {
                    VStack(spacing:0) {
                        ForEach(model.state.folders) { folder in
                            if folder.id != model.state.folders.first?.id { Divider() }
                            FolderRow(folder:folder)
                                .draggable("folder:" + folder.id)
                                .dropDestination(for:String.self) { values,_ in
                                    guard let raw = values.first, raw.hasPrefix("folder:") else { return false }
                                    let source = String(raw.dropFirst(7))
                                    guard let index = model.state.dropIndex(for: source, onto: folder.id) else { return false }
                                    return model.send("editList", ["id": source, "index": index])
                                }
                        }
                    }.surface()
                }
                Text("Templates").sectionLabel()
                VStack(spacing:0) {
                    ForEach(model.state.templates.prefix(3)) { template in
                        Button { model.path.append(.template(template.id)) } label: { TemplateLink(name:template.name,detail:stepCount(template.count-1)) }
                        Divider()
                    }
                    Button { model.path.append(.templates) } label: { TemplateLink(name:"All templates",detail:nil) }
                }.surface()
                Button { model.path.append(.archive) } label: {
                    let archived = model.state.lists.filter { $0.archived && $0.deletedAt == nil }.count
                    HStack { Text(archived == 1 ? "Archived · 1 list" : "Archived · \(archived) lists"); Spacer(); Image(systemName:"chevron.right") }
                        .foregroundStyle(Color.muted).frame(minHeight:44)
                }
            }.padding(20)
        }.background(Color.paper)
    }
}
private struct TemplateLink: View {
    let name: String
    let detail: String?
    var body: some View {
        HStack(spacing:12) {
            Image(systemName:"doc.on.doc").foregroundStyle(Color.muted).accessibilityHidden(true)
            Text(name).multilineTextAlignment(.leading)
            Spacer(minLength:0)
            if let detail { Text(detail).font(.bodyText(13)).foregroundStyle(Color.muted) }
            Image(systemName:"chevron.right").foregroundStyle(Color.muted).accessibilityHidden(true)
        }.foregroundStyle(Color.ink).padding(.horizontal,16).padding(.vertical,8).frame(minHeight:52).contentShape(Rectangle())
    }
}
struct FolderRow: View {
    @Environment(Planner.self) var model
    let folder: TaskFolder
    var body: some View {
        let locked = folder.isPrivate && !model.state.unlocked
        let tasks = model.state.roots(folder.id)
        let total = tasks.reduce(0) { $0 + $1.total }
        let done = tasks.reduce(0) { $0 + $1.completed }
        HStack {
            Button { model.path.append(.folder(folder.id)) } label: {
                HStack(spacing:12) {
                    RoundedRectangle(cornerRadius:6).fill(Color.folder(folder.color)).frame(width:28,height:28)
                    VStack(alignment:.leading,spacing:4) {
                        Text(folder.name).font(.bodyText(16,bold:true))
                        if !locked {
                            // 06 Lists row / DESIGN task row: progress fraction "2 of 4" (done of total).
                            Text(total == 0 ? "No tasks" : "\(done) of \(total)").font(.bodyText(13)).foregroundStyle(Color.muted)
                        }
                    }
                    Spacer()
                    if locked { Image(systemName:"lock") }
                    else if !folder.archived { Image(systemName:"chevron.right").foregroundStyle(Color.muted) }
                }.contentShape(Rectangle())
            }.foregroundStyle(Color.ink)
            if folder.archived && !locked {
                Button("Unarchive") { model.send("editList",["id":folder.id,"archived":false],toast:"List restored") }
            }
        }.padding(.horizontal,16).frame(minHeight:68)
    }
}
struct ArchiveScreen: View {
    @Environment(Planner.self) var model
    var body: some View {
        let folders = model.state.lists.filter { $0.archived && $0.deletedAt == nil }
        ScrollView {
            VStack(alignment:.leading,spacing:20) {
                PageHeader(back:model.backTitle,title:"Archived")
                TrackerArchive()
                if folders.isEmpty { Text("No archived lists.").foregroundStyle(Color.muted) }
                VStack(spacing:0) {
                    ForEach(folders) { folder in FolderRow(folder:folder) }
                }.surface()
                Label("Archived lists keep their tasks and history.",systemImage:"info.circle").font(.bodyText(14)).foregroundStyle(Color.muted)
            }.padding(20)
        }.background(Color.paper)
    }
}
struct FolderScreen: View {
    @Environment(Planner.self) var model
    let id: String
    var body: some View {
        if let folder = model.state.folder(id), folder.deletedAt == nil {
            if folder.isPrivate && !model.state.unlocked { LockScreen() }
            else { FolderContent(folder:folder) }
        } else { MissingRecord() }
    }
}
struct MissingRecord: View {
    @Environment(\.dismiss) var dismiss
    var body: some View { Button("Go back") { dismiss() }.onAppear { dismiss() } }
}
struct LockScreen: View {
    @Environment(Planner.self) var model
    var body: some View {
        VStack(alignment:.leading) {
            NavBack(title:"Back")
            Spacer()
            VStack(spacing:18) {
                Image(systemName:"lock").font(.title).foregroundStyle(Color.blueInk).frame(width:68,height:68).background(Color.wash,in:Circle())
                Text("Private").font(.head(24))
                Text(model.lock.message ?? "Unlock with biometrics or your device passcode.").foregroundStyle(Color.muted).multilineTextAlignment(.center)
                Button { Task { await model.unlock() } } label: { Text("Unlock").fullButton() }.disabled(model.lock.isAuthenticating)
            }.padding(28).surface()
            Text("Private lists stay hidden until you unlock.").font(.bodyText(13)).foregroundStyle(Color.muted).frame(maxWidth:.infinity)
            Spacer()
        }.padding(20).frame(maxWidth:.infinity).background(Color.paper)
    }
}
struct FolderContent: View {
    @Environment(Planner.self) var model
    var folder: TaskFolder
    @State private var ready = false
    var body: some View {
        let roots = model.state.roots(folder.id).openFirst
        let count = roots.reduce(0) { $0 + $1.total }
        let done = roots.reduce(0) { $0 + $1.completed }
        ScrollView {
            VStack(alignment:.leading,spacing:16) {
                if model.selecting { SelectionHeader(items:ready ? model.state.visible.filter { $0.listId == folder.id && $0.ready } : model.state.rows(roots,closed:model.closed)) }
                else {
                    HStack {
                        NavBack(title:folder.archived ? "Archived" : "Lists")
                        Spacer()
                        Menu {
                            if !folder.archived {
                                Button("Edit list") { model.modal = .folder(folder.id) }
                                Button("Select tasks") { model.selecting = true }.disabled(roots.isEmpty)
                                Button("Save as template") { model.listToTemplate(folder.id) }.disabled(roots.isEmpty)
                                HistoryButtons()
                                Button("Delete list",role:.destructive) {
                                    if model.send("deleteList",["id":folder.id],toast:"List deleted") { model.path.removeLast() }
                                }
                            }
                            Button(folder.archived ? "Unarchive" : "Archive") {
                                if model.send("editList",["id":folder.id,"archived":!folder.archived],toast:folder.archived ? "List restored":"List archived") { model.path.removeLast() }
                            }
                        } label: { Image(systemName:"ellipsis").frame(width:44,height:44) }.accessibilityLabel("List menu")
                    }
                }
                Text(folder.name).font(.head()).tracking(-0.6)
                HStack {
                    if count > 0 { ProgressView(value:Double(done),total:Double(count)).tint(.moss) }
                    Text("\(done) of \(count) tasks done").font(.bodyText(14)).foregroundStyle(Color.muted)
                }
                if folder.archived { Label("Archived · Read only",systemImage:"archivebox").foregroundStyle(Color.muted) }
                let available = model.state.visible.filter { $0.listId == folder.id && $0.ready }
                Button { ready.toggle() } label: { Label("Ready · \(available.count)",systemImage:ready ? "checkmark.circle.fill" : "circle").chip(active:ready) }
                if ready { TaskGroup(items:available) }
                else if !roots.isEmpty { TaskGroup(items:roots,nested:true) }
                if !folder.archived && !model.selecting {
                    Button { model.modal = .capture(folder.id,nil,false) } label: {
                        Label(roots.isEmpty ? "Add your first task" : "Add task",systemImage:"plus")
                            .frame(maxWidth:.infinity,minHeight:48,alignment:.leading)
                    }.dropDestination(for:String.self) { values,_ in
                        guard let first = values.first else { return false }
                        return model.send("moveTasks",["ids":[first],"listId":folder.id],toast:"Task moved")
                    }
                }
                OrbClearance()
            }.padding(20)
        }.background(Color.paper)
    }
}
struct Branch: View {
    static let chevron: CGFloat = 36
    /// Leading inset for a nesting depth; strictly increasing up to six levels.
    static func indent(_ depth: Int) -> CGFloat { CGFloat(min(depth,6)) * 18 }
    @Environment(Planner.self) var model
    let item: Item
    let depth: Int
    /// False only for a flat list (no row has steps): then no chevron column is needed at all.
    var outline = true
    @State private var target = false
    var body: some View {
        let children = model.hasSteps(item.id) ? model.state.children(item.id).openFirst : []
        let expanded = !model.closed.contains(item.id)
        VStack(spacing:0) {
            HStack(spacing:0) {
                // The chevron column is always reserved, so a row's text indent depends only on its depth:
                // a child never sits left of a parent that happens to have a disclosure chevron.
                Group {
                    if !children.isEmpty {
                        Button { if expanded { model.closed.insert(item.id) } else { model.closed.remove(item.id) } } label: { Image(systemName:expanded ? "chevron.down":"chevron.right").font(.caption).frame(width:Self.chevron,height:44) }
                            .accessibilityLabel("Steps of \(item.title)").accessibilityValue(expanded ? "Expanded" : "Collapsed")
                    } else if outline { Color.clear.frame(width:Self.chevron,height:1).accessibilityHidden(true) }
                }
                TaskLine(item:item,wash:false)
                if !model.isArchived && !model.selecting {
                    Image(systemName:"line.3.horizontal").iconFont(14).foregroundStyle(Color.muted.opacity(0.7))
                        .frame(width:36,height:44).draggable(item.id).accessibilityLabel("Move \(item.title)")
                }
            }
            .padding(.leading,Self.indent(depth))
            .background(target || model.selecting && model.selected.contains(item.id) ? Color.wash : Color.clear)
            .dropDestination(for:String.self) { values, location in
                guard !model.isArchived, let id = values.first, id != item.id, let source = model.state.item(id) else { return false }
                var fields: [String:Any] = ["ids":[id]]
                fields["listId"] = item.listId
                if location.x > Self.indent(depth) + (outline ? Self.chevron : 0) + 50 && location.y > (model.compact ? 10 : 13) && location.y < (model.compact ? 34 : 45) {
                    fields["parentId"] = item.id
                    model.closed.remove(item.id)
                } else {
                    fields["parentId"] = item.parentId
                    let siblings = model.state.tasks.filter { $0.listId == item.listId && $0.parentId == item.parentId && $0.deletedAt == nil && $0.id != source.id }
                    fields["index"] = (siblings.firstIndex { $0.id == item.id } ?? 0) + (location.y > (model.compact ? 22 : 28) ? 1:0)
                }
                return model.send("moveTasks",fields,toast:"Task moved")
            } isTargeted: { target = $0 }
            if expanded && !children.isEmpty {
                ForEach(children) { child in
                    Divider().padding(.leading,20)
                    Branch(item:child,depth:depth+1)
                }
            }
        }
    }
}
