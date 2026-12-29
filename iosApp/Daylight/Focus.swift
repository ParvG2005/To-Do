import SwiftUI
import ActivityKit

/// Draws again each second while a session runs. The number comes from the moments of the session, never from a counter.
private struct FocusTick<Content: View>: View {
    let session: FocusSession
    @ViewBuilder let content: (Int64) -> Content
    var body: some View {
        if session.isRunning, let from = session.countFrom {
            TimelineView(.periodic(from: FocusSession.date(from), by: 1)) { content(session.measured(at: max($0.date, .now))) }
        } else { content(session.elapsed) }
    }
}

// MARK: Starting one

struct FocusStartRow: View {
    @Environment(Planner.self) private var model
    let item: Item
    var body: some View {
        let running = model.session.map { !$0.isOver && $0.taskId == item.id } ?? false
        if !item.done, !model.isArchived {
            Button { model.focusOn(item) } label: {
                Label(running ? "Focus is running" : "Start focus", systemImage: "timer").tonalButton()
            }.buttonStyle(.plain)
        }
    }
}
/// How long, or a stopwatch.
struct FocusStartSheet: View {
    @Environment(Planner.self) private var model
    @Environment(\.dismiss) private var dismiss
    let start: FocusStart
    @State private var typed: String
    init(start: FocusStart) {
        self.start = start
        _typed = State(initialValue: String(start.minutes ?? 25))
    }
    var body: some View {
        let minutes = minutesTyped(typed)
        MinuteSheet(title: "Start focus", isPrivate: !model.state.isPublic([start.taskId]), room: 490) {
            Section { Text(model.tasksById[start.taskId]?.title ?? "").font(.type(.titleMd)) }
            Section { MinuteChoices(usual: [15, 25, 45, 60], chosen: minutes) { typed = String($0) }; MinuteField(typed: $typed) }
        } buttons: {
            Button { model.startFocus(start, minutes) } label: { Text("Start timer").fullButton().opacity(minutes == nil ? 0.4 : 1) }.disabled(minutes == nil)
            Button { model.startFocus(start, nil) } label: { Text("Stopwatch").tonalButton() }
        }
    }
}
struct FocusMoreSheet: View {
    @Environment(Planner.self) private var model
    @State private var typed = ""
    var body: some View {
        let minutes = minutesTyped(typed)
        MinuteSheet(title: "Add time", isPrivate: false, room: 350) {
            Section { MinuteChoices(usual: [5, 10, 15, 30], chosen: minutes) { typed = String($0) }; MinuteField(typed: $typed) }
        } buttons: {
            Button {
                model.modal = nil
                if let minutes { model.extendFocus(minutes) }
            } label: { Text("Add").fullButton().opacity(minutes == nil ? 0.4 : 1) }.disabled(minutes == nil)
        }
    }
}
private struct MinuteSheet<Fields: View, Buttons: View>: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var textSize
    @Environment(\.verticalSizeClass) private var height
    let title: String
    let isPrivate: Bool
    let room: CGFloat
    @ViewBuilder let fields: () -> Fields
    @ViewBuilder let buttons: () -> Buttons
    var body: some View {
        // The buttons stay in sight while there is room for them.
        let pinned = !textSize.isAccessibilitySize && height != .compact
        let choices = VStack(spacing: 10) { buttons() }.buttonStyle(.plain)
        NavigationStack {
            Form {
                fields()
                if !pinned { Section { choices }.listRowBackground(Color.clear).listRowInsets(EdgeInsets()) }
            }.scrollContentBackground(.hidden).background(Color.paper)
                .safeAreaInset(edge: .bottom, spacing: 0) {
                    if pinned { choices.padding(.horizontal, 20).padding(.vertical, 12).background(Color.paper.ignoresSafeArea(edges: .bottom)) }
                }
                .navigationTitle(title).navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }.draft(false, isPrivate: isPrivate).sheetRoom(room)
    }
}

// MARK: The way back from the main screens

struct FocusBar: View {
    @Environment(Planner.self) private var model
    let session: FocusSession
    var body: some View {
        HStack(spacing: 4) {
            Button { model.show(.focus) } label: {
                HStack(spacing: 10) {
                    Text(session.title ?? "Private task").lineLimit(1).truncationMode(.tail).frame(maxWidth: .infinity, alignment: .leading)
                    if session.isOver { Text("Time is up").foregroundStyle(Color.blueInk) }
                    else {
                        FocusTick(session: session) { measured in
                            Text(session.face(measured)).monospacedDigit().foregroundStyle(Color.blueInk)
                                .accessibilityLabel((session.isRunning ? "" : "Paused, ") + session.inWords(measured))
                        }.fixedSize()
                    }
                }.font(.type(.titleMd)).padding(.leading, 18).padding(.trailing, session.isOver ? 18 : 0).frame(minHeight: 48).contentShape(Rectangle())
            }.accessibilityElement(children: .combine).accessibilityHint("Opens the Focus session").accessibilityIdentifier("FocusBar")
            if !session.isOver {
                Button { model.changeFocus { session.isRunning ? $0.pauseFocus() : $0.resumeFocus() } } label: {
                    Image(systemName: session.isRunning ? "pause.fill" : "play.fill").iconFont(17).foregroundStyle(Color.blueInk).frame(width: 48, height: 48).contentShape(Rectangle())
                }.accessibilityLabel(session.isRunning ? "Pause" : "Resume")
            }
        }.buttonStyle(.plain).background(Color.wash, in: RoundedRectangle(cornerRadius: 24))
    }
}

// MARK: The page

struct FocusScreen: View {
    @Environment(Planner.self) private var model
    @Environment(\.dynamicTypeSize) private var textSize
    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Button { model.path.removeLast() } label: {
                    HStack(spacing: 6) { Image(systemName: "chevron.down").iconFont(14, weight: .semibold); Text("Minimise") }.foregroundStyle(Color.muted).frame(minHeight: 44).contentShape(Rectangle())
                }.buttonStyle(.plain)
                Spacer()
            }.padding(.horizontal, 20)
            if let session = model.session {
                let steps = model.focusSteps(session)
                GeometryReader { room in
                    let low = room.size.height < (textSize.isAccessibilitySize ? 760 : textSize > .xxLarge ? 560 : 440)
                    if low, room.size.width > room.size.height {
                        // On its side the steps stand beside the time.
                        HStack(alignment: .top, spacing: 20) {
                            ScrollView { VStack(spacing: 0) { FocusHead(session: session); FocusFoot(session: session, scrolls: true) }.frame(minHeight: room.size.height) }
                            if !steps.isEmpty { FocusSteps(steps: steps, session: session) }
                        }.safeAreaInset(edge: .bottom, spacing: 0) { FocusMessage() }
                    } else if low {
                        // No room for a list of its own: the page scrolls.
                        ScrollView { LazyVStack(spacing: 0) { FocusHead(session: session); FocusFoot(session: session, scrolls: true); FocusStepRows(steps: steps, session: session) } }.safeAreaInset(edge: .bottom, spacing: 0) { FocusMessage() }
                    } else {
                        VStack(spacing: 0) {
                            if steps.isEmpty { Spacer(minLength: 0) }
                            FocusHead(session: session)
                            if steps.isEmpty { Spacer(minLength: 0); Spacer(minLength: 0) } else { FocusSteps(steps: steps, session: session).padding(.top, 16) }
                            FocusFoot(session: session).overlay(alignment: .top) { FocusMessage().alignmentGuide(.top) { $0[.bottom] } }
                        }
                    }
                }.padding(.horizontal, 20)
            } else { Spacer() }
        }.background(Color.paper)
            // Finished here or outside the app, or gone with its task: there is nothing left to show.
            .onChange(of: model.session == nil, initial: true) { if $1, model.path.last == .focus { model.path.removeLast() } }
    }
}
private struct FocusMessage: View {
    @Environment(Planner.self) private var model
    var body: some View { if let message = model.message { MessageBar(message: message).padding(.horizontal, -20) } }
}
private struct FocusHead: View {
    @Environment(Planner.self) private var model
    @Environment(\.dynamicTypeSize) private var textSize
    @ScaledMetric(relativeTo: .largeTitle) private var scale = 1.0
    let session: FocusSession
    private func at(_ ms: Int64) -> String { Dates.clock(FocusSession.date(ms), model.state.settings.timeFormat) }
    var body: some View {
        VStack(spacing: 0) {
            if let task = session.taskId.flatMap({ model.tasksById[$0] }) {
                Button { model.show(.item(task.id)) } label: {
                    VStack(spacing: 4) {
                        Text(task.title).font(.head(24)).foregroundStyle(Color.ink).lineLimit(textSize.isAccessibilitySize ? nil : 3).accessibilityAddTraits(.isHeader)
                        Text(model.parents(task.id).last?.title ?? model.state.folder(task.listId)?.name ?? "Inbox").font(.type(.bodyMd)).foregroundStyle(Color.muted)
                    }.multilineTextAlignment(.center).padding(8).frame(maxWidth: .infinity).contentShape(Rectangle())
                }.buttonStyle(.plain).accessibilityHint("Opens the task")
            } else {
                Text("Private task").font(.head(24)).accessibilityAddTraits(.isHeader).padding(.top, 8)
                Button("Unlock to see it") { Task { await model.unlock() } }.frame(minHeight: 44).foregroundStyle(Color.blueInk)
            }
            FocusTick(session: session) { measured in
                VStack(spacing: 0) {
                    if session.isOver {
                        Text("Time is up").font(.head(32)).padding(.vertical, 16).accessibilityAddTraits(.isHeader)
                    } else {
                        // Already large: with large text it grows only as far as the screen is wide.
                        Text(session.face(measured)).font(.custom(DaylightFonts.headline, fixedSize: 72 * min(max(scale, 1), 1.2))).monospacedDigit().lineLimit(1).minimumScaleFactor(0.5)
                            .padding(.top, 8).accessibilityLabel(session.inWords(measured)).accessibilityIdentifier("FocusTime").accessibilityAddTraits(.updatesFrequently)
                    }
                    HStack(spacing: 6) {
                        if session.state == "paused" { Text("Paused").font(.type(.labelLg)) }
                        LengthText(note).font(.type(.bodyMd)).foregroundStyle(Color.muted).multilineTextAlignment(.center)
                    }
                    if let length = session.length { FocusRail(part: Double(measured) / Double(length)).padding(.top, 14) }
                }
            }
        }.frame(maxWidth: .infinity)
    }
    private var note: String {
        let whole = session.length.map { Int($0 / 60_000).durationLabel }
        if session.isOver { return Int(session.elapsed / 60_000).durationLabel + " measured" + (session.endsAt.map { " · ended " + at($0) } ?? "") }
        if session.state == "paused" { return whole.map { "of " + $0 } ?? "Stopwatch" }
        if let whole, let end = session.endsAt { return "of \(whole) · ends " + at(end) }
        return "since " + at(session.startedAt)
    }
}
/// The length of the timer as a day from dawn to dusk, with a tick at now. The time above it says the same in words.
private struct FocusRail: View {
    let part: Double
    var body: some View {
        GeometryReader { room in
            Capsule().fill(LinearGradient(colors: [.railDawn, .railDay, .railDusk], startPoint: .leading, endPoint: .trailing))
                .overlay(Capsule().strokeBorder(Color.line, lineWidth: 1)).frame(height: 8).frame(maxHeight: .infinity)
                .overlay(alignment: .leading) { Capsule().fill(Color.ink).frame(width: 2).offset(x: min(max(part, 0), 1) * (room.size.width - 2)) }
        }.frame(height: 16).accessibilityHidden(true)
    }
}
private struct FocusFoot: View {
    @Environment(Planner.self) private var model
    let session: FocusSession
    /// With little room the buttons come first, so the note doesn't push them off the screen.
    var scrolls = false
    var body: some View {
        VStack(spacing: 8) {
            if !scrolls { FocusNotTold(session: session) }
            // Beside each other while the words fit, and a little closer on a narrow screen.
            ViewThatFits(in: .horizontal) { HStack(spacing: 12) { buttons(20) }; HStack(spacing: 8) { buttons(14) }; VStack(spacing: 8) { buttons(20) } }
            Text(session.done ? "This is done. Finish to keep the time." : "Finishing keeps the task open.").font(.type(.bodySm)).foregroundStyle(Color.muted).multilineTextAlignment(.center)
            if scrolls { FocusNotTold(session: session) }
        }.frame(maxWidth: .infinity).padding(.vertical, 12)
    }
    @ViewBuilder private func buttons(_ side: CGFloat) -> some View {
        if session.isOver { quiet("Add time", side) { model.modal = .focusMore } }
        else if session.length != nil { quiet("Add \(FocusSurface.more) min", side) { model.extendFocus(Int(FocusSurface.more)) } }
        if session.isRunning { main("Pause") { model.changeFocus { $0.pauseFocus() } } }
        else if !session.isOver { main("Resume") { model.changeFocus { $0.resumeFocus() } } }
        if session.isOver { main("Finish", model.finishFocus) } else { quiet("Finish", side, model.finishFocus) }
    }
    private func quiet(_ name: String, _ side: CGFloat, _ run: @escaping () -> Void) -> some View {
        Button(action: run) { Text(name).font(.type(.titleMd)).lineLimit(1).foregroundStyle(Color.ink).padding(.horizontal, side).frame(minHeight: 48).background(Color.tray, in: Capsule()).contentShape(Capsule()) }.buttonStyle(.plain)
    }
    private func main(_ name: String, _ run: @escaping () -> Void) -> some View {
        Button(action: run) { Text(name).font(.type(.titleMd)).lineLimit(1).foregroundStyle(.white).padding(.horizontal, 30).frame(minWidth: 120, minHeight: 48).background(Color.action, in: Capsule()).contentShape(Capsule()) }.buttonStyle(.plain)
    }
}
/// What the person misses without a permission, in the place where it matters.
private struct FocusNotTold: View {
    @Environment(Planner.self) private var model
    @Environment(\.scenePhase) private var phase
    let session: FocusSession
    var body: some View {
        if let (text, button, run) = note {
            VStack(spacing: 0) {
                Text(text).font(.type(.bodySm)).foregroundStyle(Color.muted).multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
                if let button { Button(button, action: run).font(.type(.labelLg)).foregroundStyle(Color.blueInk).frame(minHeight: 44) }
            }.id(phase)
        }
    }
    private var note: (String, String?, () -> Void)? {
        let words = FocusNote(timer: session.length != nil && !session.isOver, told: !model.reminders.unavailable, shown: ActivityAuthorizationInfo().areActivitiesEnabled,
                              full: !FocusAlert.fits(beside: model.reminders.report.scheduled))
        guard let text = words.text else { return nil }
        // Only for what still counts: a stopwatch has no alert.
        if words.asksAlerts { return (text, "Turn on alerts", { model.reminders.enable() }) }
        if words.shown { return (text, nil, {}) }
        return (text, "Open Settings", { if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) } })
    }
}
/// `told`: notifications are allowed. `shown`: Live Activities are on. `full`: iOS holds as many alerts as it takes, all for tasks.
struct FocusNote {
    let timer, told, shown: Bool
    var full = false
    var asksAlerts: Bool { timer && !told }
    var text: String? {
        switch (timer && !told, !shown) {
        case (true, true): "Notifications and Live Activities are off. The time shows only in Daylight, and nothing tells you when it is up."
        case (true, false): "Notifications are off, so nothing tells you when the time is up while Daylight is closed."
        case (false, true): "Live Activities are off, so the time shows only in Daylight." + (timer ? full ? " No alert is free to tell you when it is up." : " You still get an alert when it is up." : "")
        case (false, false): timer && full ? "Your task reminders use every alert iOS allows, so nothing tells you when the time is up while Daylight is closed." : nil
        }
    }
}

// MARK: Its steps

private struct FocusSteps: View {
    let steps: [FocusStep]
    let session: FocusSession
    var body: some View {
        ScrollView { LazyVStack(spacing: 0) { FocusStepRows(steps: steps, session: session) } }.scrollBounceBehavior(.basedOnSize).accessibilityIdentifier("FocusSteps")
    }
}
private struct FocusStepRows: View {
    @Environment(Planner.self) private var model
    let steps: [FocusStep]
    let session: FocusSession
    var body: some View {
        if !steps.isEmpty {
            let top = steps.filter { $0.depth == 0 }
            HStack {
                Text("Steps").sectionLabel()
                Spacer()
                Text("\(top.reduce(0) { $0 + $1.ready }) of \(top.reduce(0) { $0 + $1.parts })").sectionText()
            }.padding(.bottom, 8)
            ForEach(Array(steps.enumerated()), id: \.element.id) { index, step in
                Button { model.toggle([step.id], complete: !step.done, occurrence: session.occurrenceId) } label: {
                    HStack(spacing: 12) {
                        Image(systemName: step.done ? "checkmark.circle.fill" : step.ready > 0 ? "minus.circle" : "circle").iconFont(22, weight: .light).foregroundStyle(step.ready > 0 ? Color.moss : Color.muted)
                        Text(step.title).strikethrough(step.done).foregroundStyle(step.done ? Color.muted : Color.ink).multilineTextAlignment(.leading)
                        Spacer(minLength: 0)
                    }.padding(.leading, 14 + 16 * CGFloat(min(step.depth, 4))).padding(.trailing, 14).padding(.vertical, 8).frame(minHeight: 52).contentShape(Rectangle())
                }.buttonStyle(.plain).accessibilityLabel((step.done ? "Reopen " : "Complete ") + step.title)
                    .accessibilityValue(step.parts > 1 && !step.done ? "\(step.ready) of \(step.parts) complete" : "").rowSurface(first: index == 0, last: index == steps.count - 1)
            }
        }
    }
}

// MARK: Keeping it right

/// Reads the session again whenever it can have changed, and puts what is outside the app in line with it.
struct FocusWatch: ViewModifier {
    @Environment(Planner.self) private var model
    @Environment(\.scenePhase) private var phase
    func body(content: Content) -> some View {
        content
            .onChange(of: model.session?.mark, initial: true) { Task { await FocusSurface.refresh() } }
            .onChange(of: phase) { if phase == .active { model.readSession(); Task { await FocusSurface.refresh() } } }
            .onReceive(NotificationCenter.default.publisher(for: .NSSystemClockDidChange)) { _ in model.reload(); Task { await FocusSurface.refresh() } }
            .onReceive(NotificationCenter.default.publisher(for: .NSSystemTimeZoneDidChange)) { _ in model.reload() }
            .task(id: model.session?.endsAt) {
                // A timer on screen reaches its end.
                while let session = model.session, session.isRunning, let end = session.endsAt {
                    do { try await Task.sleep(for: .seconds(max(0.05, FocusSession.date(end).timeIntervalSinceNow))) } catch { return }
                    model.readSession()
                }
            }
            .alert("End the other session?", isPresented: Binding(get: { model.switching != nil }, set: { if !$0 { model.switching = nil } }), presenting: model.switching) { ask in
                Button("End it and start") { model.startFocus(ask.start, ask.minutes, replace: true) }
                Button("Cancel", role: .cancel) {}
            } message: { Text("You’re still focusing on \($0.running). Its time is kept.") }
    }
}
