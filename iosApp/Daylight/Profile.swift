import SwiftUI

extension Page {
    /// What a page is called on the back button of the one it opened. Other pages go by their tab.
    var title: String? {
        switch self {
        case .settings: "Settings"
        case .arrange: "Preferences"
        case .profile: "Profile"
        case .goals: "Goals"
        case .goal: "Goal"
        case .progress: "My progress"
        case .progressTasks(let what, _): ProgressBehind.title(what)
        default: nil
        }
    }
}

extension Planner {
    /// The screen under `page`. It stays the same while others are open on top.
    func backTitle(_ page: Page) -> String {
        guard let at = path.lastIndex(of: page), at > 0 else { return tab.rawValue }
        return path[at - 1].title ?? tab.rawValue
    }
    /// "Good morning, Asha", or without the name when there is none or it is hidden.
    var greeting: String {
        let hour = Calendar.current.component(.hour, from: now)
        return ((5...11).contains(hour) ? "Good morning" : (12...16).contains(hour) ? "Good afternoon" : "Good evening") + (person.greetingName.map { ", " + $0 } ?? "")
    }
    /// The optional first things that are neither done nor hidden.
    var firstSteps: [String] {
        let steps = (try? JSONDecoder().decode([FirstStep].self, from: Data(store.firstSteps().utf8))) ?? []
        return steps.filter { !$0.done && !$0.dismissed }.map(\.id)
    }
    func hideSteps(_ ids: [String]) {
        for id in ids { _ = store.dismissFirstStep(id: id) }
        reload()
    }
    func start(_ step: String) {
        switch step {
        case "template": path.append(.templates)
        case "tracker": modal = .trackStart
        case "goal": modal = .editGoal(nil)
        default:
            modal = .capture(nil, nil, false)
            guard step == "block" else { return }
            // Work today at the next full hour. An unfinished task keeps the time it has.
            let form = creation(list: nil, parent: nil), hour = min(23, Calendar.current.component(.hour, from: now) + 1)
            if form.task.work == nil, let at = Calendar.current.date(bySettingHour: hour, minute: 0, second: 0, of: now) { form.task.setWork(.new(at)) }
        }
    }
    func backup(includePrivate: Bool, includeProfile: Bool) throws -> BackupReceipt {
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "1.0"
        return try BackupReceipt.read(store.exportBackup(includePrivate: includePrivate, includeProfile: includeProfile, appVersion: version))
    }
}

struct FirstStepLine: Identifiable {
    let id, title, icon: String
    static let all = [
        FirstStepLine(id: "template", title: "Try a starter template", icon: "doc.on.doc"),
        FirstStepLine(id: "task", title: "Add a task", icon: "plus.circle"),
        FirstStepLine(id: "block", title: "Reserve time for a task", icon: "calendar.badge.clock"),
        FirstStepLine(id: "tracker", title: "Start a tracker", icon: "chart.line.uptrend.xyaxis"),
        FirstStepLine(id: "goal", title: "Set a goal", icon: "flag")
    ]
}

// MARK: The avatar and the bar it stands in

/// The initials in a circle, or a figure while there is no name to show.
struct Initials: View {
    @Environment(Planner.self) private var model
    private let scale = IconScale()
    let size: CGFloat
    init(size: CGFloat) { self.size = size }
    var body: some View {
        let side = size * scale.value
        Group {
            if let initials = model.person.initials {
                Text(initials).font(.custom(DaylightFonts.bodySemibold, fixedSize: side * 0.4)).lineLimit(1).minimumScaleFactor(0.6).padding(.horizontal, 3)
            } else { Image(systemName: "person.fill").font(.system(size: side * 0.45)) }
        }.foregroundStyle(Color.blueInk).frame(width: side, height: side).background(Color.wash, in: Circle()).accessibilityHidden(true)
    }
}
/// Opens Profile. The assistant's button keeps clear of it.
struct Avatar: View {
    @Environment(Planner.self) private var model
    var body: some View {
        Button { model.path.append(.profile) } label: { Initials(size: 32).frame(minWidth: 44, minHeight: 44, alignment: .trailing).contentShape(Rectangle()) }
            .accessibilityLabel("Profile").keepsClearOfAssistant()
    }
}
/// The top of a main screen: its title, its buttons, and the avatar at the right. The title gives way first and wraps between
/// words. When its longest word has no room beside the buttons, they take a line of their own under it.
struct TitleBar<Title: View, Actions: View>: View {
    /// The largest text of the title, to measure its words.
    let words: String
    var size: CGFloat = 32
    @ViewBuilder let title: Title
    @ViewBuilder let actions: Actions
    var body: some View {
        TitleLayout {
            VStack(alignment: .leading, spacing: 4) { title }.frame(maxWidth: .infinity, alignment: .leading)
            VStack { ForEach(words.split(separator: " "), id: \.self) { Text($0).font(.head(size)).fixedSize() } }.hidden().accessibilityHidden(true).allowsHitTesting(false)
            HStack(spacing: 0) { actions }.fixedSize()
            Avatar()
        }.foregroundStyle(Color.ink)
    }
}
private struct TitleLayout: Layout {
    private func measure(_ width: CGFloat, _ parts: Subviews) -> (title: CGSize, row: CGSize, end: CGSize, beside: Bool) {
        let row = parts[2].sizeThatFits(.unspecified), end = parts[3].sizeThatFits(.unspecified)
        let beside = parts[1].sizeThatFits(.unspecified).width <= width - end.width - row.width
        let room = max(0, width - end.width - (beside ? row.width : 0))
        return (CGSize(width: room, height: parts[0].sizeThatFits(ProposedViewSize(width: room, height: nil)).height), row, end, beside)
    }
    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? 320, m = measure(width, subviews)
        return CGSize(width: width, height: m.beside ? max(m.title.height, m.end.height, m.row.height) : max(m.title.height, m.end.height) + m.row.height)
    }
    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let m = measure(bounds.width, subviews)
        subviews[0].place(at: bounds.origin, proposal: ProposedViewSize(m.title))
        subviews[1].place(at: bounds.origin, proposal: .unspecified)
        // In line with the first row of the title, whatever stands under it.
        subviews[3].place(at: CGPoint(x: bounds.maxX, y: bounds.minY), anchor: .topTrailing, proposal: .unspecified)
        if m.beside { subviews[2].place(at: CGPoint(x: bounds.maxX - m.end.width, y: bounds.minY + max(0, m.end.height - m.row.height) / 2), anchor: .topTrailing, proposal: .unspecified) }
        else { subviews[2].place(at: CGPoint(x: bounds.maxX, y: bounds.maxY), anchor: .bottomTrailing, proposal: .unspecified) }
    }
}

// MARK: Rows shared by Profile, goals and My progress

/// A row that opens another page.
struct PageLink: View {
    let title: String
    var note: String?
    var icon: String?
    /// What the icon says, when it says something the text doesn't.
    var iconLabel: String?
    let open: () -> Void
    var body: some View {
        Button(action: open) {
            HStack(spacing: 10) {
                if let icon { Image(systemName: icon).iconFont(18).foregroundStyle(Color.muted).frame(width: 26).accessibilityLabel(iconLabel ?? "").accessibilityHidden(iconLabel == nil) }
                VStack(alignment: .leading, spacing: 2) {
                    LengthText(title).foregroundStyle(Color.ink)
                    if let note { LengthText(note).font(.type(.bodySm)).foregroundStyle(Color.muted) }
                }.multilineTextAlignment(.leading)
                Spacer(minLength: 0)
                Image(systemName: "chevron.right").iconFont(13, weight: .semibold).foregroundStyle(Color.muted).accessibilityHidden(true)
            }.padding(.horizontal, 14).padding(.vertical, 8).frame(minHeight: 52).contentShape(Rectangle())
        }.buttonStyle(.plain).accessibilityElement(children: .combine)
    }
}
/// Rows in one rounded panel, with a line between them.
struct Panel<Data: RandomAccessCollection, Row: View>: View where Data.Element: Identifiable {
    let rows: Data
    @ViewBuilder let row: (Data.Element) -> Row
    init(_ rows: Data, @ViewBuilder row: @escaping (Data.Element) -> Row) { self.rows = rows; self.row = row }
    var body: some View {
        VStack(spacing: 0) {
            ForEach(rows) { item in
                if item.id != rows.first?.id { Divider() }
                row(item)
            }
        }.surface()
    }
}

// MARK: Profile

struct ProfileScreen: View {
    @Environment(Planner.self) private var model
    var body: some View {
        let goals = model.goals, open = model.firstSteps, steps = FirstStepLine.all.filter { open.contains($0.id) }
        let pinned = (goals ?? []).filter { $0.pinned && !$0.archived }
        ScrollView {
            VStack(alignment: .leading, spacing: 10) {
                PageBar(back: model.backTitle(.profile), title: "Profile") {
                    if model.person.name != nil { BarButton(title: "Edit") { model.modal = .editProfile } }
                }
                HStack(spacing: 16) {
                    Initials(size: 56)
                    if model.person.name == nil {
                        Button { model.modal = .editProfile } label: { Text("Add your name").font(.type(.titleMd)).foregroundStyle(Color.blueInk).frame(minHeight: 44).contentShape(Rectangle()) }
                    } else if let name = model.person.greetingName { Text(name).typeStyle(.headlineMd) }
                    else { Text("Your name is hidden").foregroundStyle(Color.muted) }
                }.padding(.vertical, 8)
                VStack(spacing: 0) {
                    PageLink(title: "My progress", note: (model.progress(ProgressRequest())?.progress?.current).map(model.progressNote)) { model.path.append(.progress(ProgressRequest())) }
                    Divider()
                    PageLink(title: "Goals", note: goals.map(Planner.goalsNote)) { model.path.append(.goals) }
                    Divider()
                    PageLink(title: "Settings") { model.path.append(.settings) }
                }.surface()
                if !pinned.isEmpty {
                    Text("Pinned goals").sectionLabel().padding(.top, 14)
                    Panel(pinned) { goal in
                        Button { model.path.append(.goal(goal.id)) } label: { GoalSummary(goal: goal).padding(14).contentShape(Rectangle()) }.buttonStyle(.plain)
                    }
                }
                if !steps.isEmpty {
                    HStack {
                        Text("First steps").sectionLabel()
                        Spacer()
                        Button { model.hideSteps(open) } label: { Text("Hide all").font(.type(.labelLg)).foregroundStyle(Color.blueInk).frame(minHeight: 44).contentShape(Rectangle()) }
                    }.padding(.top, 6)
                    Panel(steps) { step in
                        HStack(spacing: 0) {
                            Button { model.start(step.id) } label: {
                                HStack(spacing: 10) {
                                    Image(systemName: step.icon).iconFont(18).foregroundStyle(Color.muted).frame(width: 26).accessibilityHidden(true)
                                    Text(step.title).multilineTextAlignment(.leading)
                                    Spacer(minLength: 0)
                                }.padding(.leading, 14).padding(.vertical, 8).frame(minHeight: 52).contentShape(Rectangle())
                            }.buttonStyle(.plain)
                            Button { model.hideSteps([step.id]) } label: { Image(systemName: "xmark").iconFont(14).foregroundStyle(Color.muted).frame(width: 48, height: 48).contentShape(Rectangle()) }
                                .accessibilityLabel("Hide: \(step.title)")
                        }
                    }
                }
            }.padding(.horizontal, 20).padding(.bottom, 32)
        }.foregroundStyle(Color.ink).background(Color.paper)
            .task(id: model.changes) { await model.readGoals(); await model.readProgress(ProgressRequest()) }
    }
}
/// A word at the end of the bar, with room to tap it.
struct BarButton: View {
    let title: String
    let action: () -> Void
    var body: some View { Button(action: action) { Text(title).frame(minWidth: 44, minHeight: 44, alignment: .trailing).contentShape(Rectangle()) } }
}
/// Back, a small title and one button. With large text the title goes under them.
struct PageBar<Trailing: View>: View {
    @Environment(\.dynamicTypeSize) private var textSize
    let back, title: String
    @ViewBuilder let trailing: Trailing
    var body: some View {
        let name = Text(title).font(.type(.titleLg)).accessibilityAddTraits(.isHeader)
        VStack(alignment: .leading, spacing: 4) {
            HStack { NavBack(title: back); Spacer(); trailing }.foregroundStyle(Color.blueInk)
                .overlay { if !textSize.isAccessibilitySize { name } }
            if textSize.isAccessibilitySize { name }
        }
    }
}

struct ProfileEditor: View {
    @Environment(Planner.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var show = true
    @State private var problem: String?
    @State private var removing = false
    @State private var read = false
    var body: some View {
        let known = model.person.name != nil
        EditorForm(title: "Edit profile", enabled: true, save: save, changed: read && (name.clean != model.person.name ?? "" || show != model.person.showName), isPrivate: false) {
            Section {
                NameField(name: $name, problem: problem, hint: "Your name stays on this device.")
                    .onChange(of: name) { problem = nil }.onSubmit { if save() { dismiss() } }
            }.listRowInsets(EdgeInsets()).listRowBackground(Color.clear)
            Toggle(isOn: $show) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Show my name")
                    Text("Turn this off on a shared device. The greeting then has no name.").font(.type(.bodySm)).foregroundStyle(Color.muted)
                }
            }.accessibilityLabel("Show my name").accessibilityHint("Turn this off on a shared device. The greeting then has no name.")
            if known {
                Button("Remove profile", role: .destructive) { removing = true }.foregroundStyle(Color.signal)
                    .confirmationDialog("Remove profile?", isPresented: $removing, titleVisibility: .visible) {
                        Button("Remove", role: .destructive) { if model.removeName() { dismiss() } }
                        Button("Cancel", role: .cancel) {}
                    } message: { Text("Your name is forgotten. Your tasks, trackers, goals and history stay.") }
            }
        }.onAppear { if !read { name = model.person.name ?? ""; show = model.person.showName; read = true } }
    }
    private func save() -> Bool {
        let known = model.person.name != nil
        // The question offers "Not now". Here the way out has another name.
        problem = model.saveName(name, show: show).map { said in
            known ? said.replacing("Not now", with: "Remove profile") : said.contains(", or") ? said.prefix { $0 != "," } + "." : said
        }
        guard problem == nil else { return false }
        model.show(Planner.Message(text: "Profile saved"))
        return true
    }
}
