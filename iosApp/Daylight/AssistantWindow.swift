import SwiftUI
#if CHECKPOINT_PREVIEW && DEBUG && targetEnvironment(simulator)
import class DaylightShared.DaylightStore

// Only the store's read-only prompt transaction crosses actors. The session's
// proposal, cancel and apply operations remain serialized on the main actor.
private struct CheckpointInput: @unchecked Sendable {
    let store: DaylightStore

    func response(for request: String) async throws -> String {
        var countError: Error?
        var tooLong = false
        let messages = store.assistantModelMessages(request: request, responseTokens: 192) { json in
            do {
                let count = try CheckpointRuntime.shared.count(messages: json)
                tooLong = count > 832
                return .init(value: Int32(clamping: count))
            } catch {
                countError = error
                return .init(value: Int32(0))
            }
        }
        if let countError { throw countError }
        guard messages != "[]" else {
            throw BackupReceipt.Failure(message: tooLong ? "Too much context for this preview. Try a more specific request." : "This request isn’t available for preview.")
        }
        try _Concurrency.Task.checkCancellation()
        return try await CheckpointRuntime.shared.generate(messages: messages)
    }
}
#endif

struct AssistantProposal: Decodable {
    struct Card: Decodable {
        let title, meta, glyph: String
        let destructive: Bool
        let items: [String]

        var symbol: String {
            switch glyph {
            case "calendar", "edit": "pencil"
            case "plus", "bell", "checkmark", "trash", "tag", "clock": glyph
            case "arrow": "arrow.right"
            case "list": "list.bullet"
            case "tracker": "chart.line.uptrend.xyaxis"
            case "undo": "arrow.uturn.backward"
            case "redo": "arrow.uturn.forward"
            default: "square.and.pencil"
            }
        }
    }
    let outcome, message, request: String
    let requiresConfirmation: Bool
    let cards: [Card]
    var canApply: Bool { outcome == "propose" && !cards.isEmpty }
    var needsReview: Bool { requiresConfirmation || cards.contains(where: \.destructive) }
    private var deletedTaskCards: [Card] {
        cards.filter { $0.glyph == "trash" && !$0.items.isEmpty && $0.meta != "List and tasks" }
    }
    var trashCount: Int { deletedTaskCards.reduce(0) { $0 + $1.items.count } }
    var countLabel: String { cards.count == 1 ? "1 change" : "\(cards.count) changes" }
    var actionLabel: String {
        if trashCount > 0 && cards.count == deletedTaskCards.count {
            return trashCount == 1 ? "Delete 1 task" : "Delete \(trashCount) tasks"
        }
        return "Confirm " + countLabel
    }
}

@MainActor @Observable final class AssistantSession {
    private(set) var proposal: AssistantProposal?
    private(set) var raw: String?
    var error: String?

    #if CHECKPOINT_PREVIEW && DEBUG && targetEnvironment(simulator)
    @ObservationIgnored private var inference: _Concurrency.Task<Void, Never>?
    private(set) var busy = false
    #endif

    func reset() {
        #if CHECKPOINT_PREVIEW && DEBUG && targetEnvironment(simulator)
        inference?.cancel()
        inference = nil
        busy = false
        #endif
        proposal = nil
        raw = nil
        error = nil
    }

    private func present(_ json: String) {
        guard let response = try? JSONDecoder().decode(AssistantProposal.self, from: Data(json.utf8)) else {
            error = "Couldn’t prepare a preview. Please try again."
            return
        }
        proposal = response
        raw = response.canApply ? json : nil
    }

    func ask(_ input: String, model: Planner) {
        let request = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard model.pro.available, !request.isEmpty else { return }
        reset()
        #if CHECKPOINT_PREVIEW && DEBUG && targetEnvironment(simulator)
        if model.usesCheckpoint {
            model.store.assistantCancel()
            busy = true
            let input = CheckpointInput(store: model.store)
            inference = _Concurrency.Task { [weak self, weak model] in
                defer {
                    if !_Concurrency.Task.isCancelled {
                        self?.busy = false
                        self?.inference = nil
                    }
                }
                do {
                    let output = try await input.response(for: request)
                    try _Concurrency.Task.checkCancellation()
                    guard let self, let model, model.pro.available else { return }
                    self.present(model.store.assistantModelPreview(request: request, response: output, schemaVersion: 5))
                } catch {
                    guard !_Concurrency.Task.isCancelled else { return }
                    self?.error = error.localizedDescription
                }
            }
            return
        }
        #endif
        present(model.store.assistantPreview(request: request))
    }

    func drop(_ index: Int, model: Planner) {
        guard model.pro.available, let raw, let proposal, proposal.cards.indices.contains(index) else { return }
        let updated = model.store.assistantDrop(proposal: raw, index: Int32(index))
        reset()
        if proposal.cards.count > 1 { present(updated) }
    }

    func confirm(model: Planner) -> Bool {
        guard model.pro.available, let raw, proposal?.canApply == true else { return false }
        let result = model.store.assistantApply(proposal: raw)
        reset()
        guard let response = try? JSONDecoder().decode(Planner.Result.self, from: Data(result.utf8)), response.ok else {
            error = "Couldn’t apply these changes. Ask again to review a fresh preview."
            model.reload()
            return false
        }
        model.didApplyAssistantChanges()
        return true
    }
}

struct AssistantOrb: View {
    var size: CGFloat = 56
    var body: some View {
        Circle().fill(Color.sheet)
            .overlay {
                Circle().stroke(AngularGradient(colors: [.railDay, .railDusk, .railDawn, .railDay],
                                               center: .center, startAngle: .degrees(-120), endAngle: .degrees(240)),
                                lineWidth: size / 24)
                    .padding(size == 56 ? 4 : 10)
                Circle().fill(Color.action).frame(width: size / 5.6, height: size / 5.6)
            }
            .frame(width: size, height: size)
            .shadow(color: .black.opacity(0.09), radius: 12, y: 7)
    }
}

// Today reports the actual layout of its empty-state actions, including any Dynamic Type growth.
struct AssistantAvoidance: PreferenceKey {
    static let defaultValue: Anchor<CGRect>? = nil
    static func reduce(value: inout Anchor<CGRect>?, nextValue: () -> Anchor<CGRect>?) {
        value = nextValue() ?? value
    }
}

/// Room at the end of a scrolling page: the capture pill is not part of the scroll inset,
/// so the last rows (and "Add task") need this much space to scroll clear of it and of the orb.
/// A docked orb sits beside the pill, outside the rows, so it needs no extra room.
struct OrbClearance: View {
    @Environment(Planner.self) private var model
    @AppStorage("assistant.orb.hidden") private var hidden = false
    @AppStorage("assistant.orb.x") private var x = 1.0
    @AppStorage("assistant.orb.y") private var y = 1.0
    var body: some View {
        let floating = model.pro.available && !hidden && !AssistantSurface.isDocked(x: x, y: y)
        Color.clear.frame(height: floating ? 136 : 72).accessibilityHidden(true)
    }
}

struct AssistantSurface: ViewModifier {
    @Environment(Planner.self) private var model
    @Environment(\.scenePhase) private var phase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var typeSize
    @AppStorage("assistant.orb.hidden") private var hidden = false
    @AppStorage("assistant.orb.x") private var x = 1.0
    @AppStorage("assistant.orb.y") private var y = 1.0
    @GestureState private var delta = CGSize.zero
    @State private var open = false
    #if CHECKPOINT_PREVIEW && DEBUG && targetEnvironment(simulator)
    @State private var startedDemo = false
    #endif
    var barHeight: CGFloat
    /// The capture pill's frame in the bottom bar (nil while the bar shows no pill).
    var dock: CGRect? = nil

    private var visible: Bool { Self.shows(model, hidden: hidden) }
    static func shows(_ model: Planner, hidden: Bool) -> Bool {
        guard model.pro.available, !hidden, !model.selecting, model.modal == nil,
              model.toConfirm.isEmpty, model.blockedAction == nil, !model.reminders.explain else { return false }
        // Hidden on Private screens: the assistant never reads them, so it would only cover content.
        switch model.path.last {
        case nil: return true
        case .folder(let id): return model.state.folder(id)?.isPrivate != true
        case .item(let id): return model.state.folder(model.state.item(id)?.listId)?.isPrivate != true
        case .tracker(let id): return model.state.tracking.item(id)?.isPrivate != true
        default: return false
        }
    }
    /// The resting (default / "Reset position") spot: bottom-right. While the bar shows the capture pill,
    /// the orb docks in the pill's lane instead of floating over the right edge of the rows.
    static func isDocked(x: Double, y: Double) -> Bool { x >= 0.999 && y >= 0.999 }
    /// Room the capture pill leaves on its trailing side for the docked orb: 20 pt margin, the orb, a 12 pt gap.
    static let dockInset: CGFloat = 20 + 56 + 12
    /// Docked orb center: in line with the pill and the rows' 20 pt trailing margin.
    static func dockedCenter(in size: CGSize, barHeight: CGFloat, pill: CGRect) -> CGPoint {
        CGPoint(x: size.width - 20 - 28, y: size.height - barHeight + pill.midY)
    }
    /// Drag end: keep the vertical position but snap to the nearer side edge, then re-apply the
    /// bounds and avoidance rules. Returns the stored (x, y) fractions.
    static func snapped(_ point: CGPoint, in size: CGSize, avoiding actions: CGRect? = nil) -> (x: Double, y: Double) {
        let vertical = max(1, size.height - 80)
        let side: Double = point.x < size.width / 2 ? 0 : 1
        let fy = min(1, max(0, (point.y - 40) / vertical))
        let final = center(x: side, y: fy, in: size, avoiding: actions)
        return ((final.x - 40) / max(1, size.width - 80), (final.y - 40) / vertical)
    }
    static func center(x: Double, y: Double, in size: CGSize, delta: CGSize = .zero,
                       avoiding actions: CGRect? = nil) -> CGPoint {
        let horizontal = max(0, size.width - 80)
        let vertical = max(0, size.height - 80)
        let proposed = CGPoint(x: 40 + min(horizontal, max(0, horizontal * x + delta.width)),
                               y: 40 + min(vertical, max(0, vertical * y + delta.height)))
        guard let actions else { return proposed }
        let blocked = actions.insetBy(dx: -40, dy: -56)
        guard blocked.contains(proposed) else { return proposed }
        let options = [CGPoint(x: proposed.x, y: blocked.maxY), CGPoint(x: proposed.x, y: blocked.minY),
                       CGPoint(x: blocked.minX, y: proposed.y), CGPoint(x: blocked.maxX, y: proposed.y)]
        let bounds = CGRect(origin: .zero, size: size).insetBy(dx: 36, dy: 36)
        func distance(_ point: CGPoint) -> CGFloat { hypot(point.x - proposed.x, point.y - proposed.y) }
        return options.filter { bounds.contains($0) }.min { distance($0) < distance($1) } ?? proposed
    }
    func body(content: Content) -> some View {
        content
            .allowsHitTesting(!open)
            .accessibilityHidden(open)
            .blur(radius: open && !reduceMotion ? 2 : 0)
            .overlayPreferenceValue(AssistantAvoidance.self) { anchor in
                if visible {
                    GeometryReader { geometry in
                        let area = CGSize(width: geometry.size.width, height: max(0, geometry.size.height - barHeight))
                        let actions = anchor.map { geometry[$0] }
                        let docked = dock.flatMap { Self.isDocked(x: x, y: y) ? Self.dockedCenter(in: geometry.size, barHeight: barHeight, pill: $0) : nil }
                        let position = docked.map { CGPoint(x: $0.x + delta.width, y: $0.y + delta.height) }
                            ?? Self.center(x: x, y: y, in: area, delta: delta, avoiding: actions)
                        let height = geometry.size.height
                        if open {
                            Color.paper.opacity(0.77).ignoresSafeArea()
                                .onTapGesture { open = false }.accessibilityHidden(true)
                            AssistantWindow(close: { open = false })
                                .frame(maxHeight: min(height, max(360, height * (typeSize.isAccessibilitySize ? 0.88 : 0.66))), alignment: .bottom)
                                .frame(maxHeight: .infinity, alignment: .bottom)
                                .transition(reduceMotion ? .opacity : .move(edge: .bottom))
                        } else if area.height >= 80, docked != nil || actions?.insetBy(dx: -28, dy: -28).contains(position) != true {
                            AssistantOrb()
                                // The hit area covers the whole orb plus its shadow, so edge taps never reach rows underneath.
                                .padding(8).contentShape(Circle())
                                .gesture(DragGesture(minimumDistance: 0, coordinateSpace: .global)
                                    .updating($delta) { value, offset, _ in offset = value.translation }
                                    .onEnded { value in
                                        let offset = value.translation
                                        if hypot(offset.width, offset.height) < 6 { open = true; return }
                                        // Dropped low on the right (including back in the pill's lane), it docks again.
                                        let point = docked.map { CGPoint(x: $0.x + offset.width, y: $0.y + offset.height) }
                                            ?? Self.center(x: x, y: y, in: area, delta: offset, avoiding: actions)
                                        let snap = Self.snapped(point, in: area, avoiding: actions)
                                        let dockable = dock != nil && snap.x == 1 && snap.y > 0.9
                                        withAnimation(reduceMotion ? nil : .spring(duration: 0.3)) { x = snap.x; y = dockable ? 1 : snap.y }
                                    })
                                .accessibilityElement(children: .ignore)
                                .accessibilityLabel("Ask Daylight")
                                .accessibilityIdentifier("AssistantOrb")
                                .accessibilityAddTraits(.isButton)
                                .accessibilityAction { open = true }
                                .accessibilityAction(named: "Reset position") { x = 1.0; y = 1.0 }
                                .position(position)
                                #if CHECKPOINT_PREVIEW && DEBUG && targetEnvironment(simulator)
                                .task(id: phase) {
                                    guard phase == .active, !startedDemo, model.usesCheckpoint, CheckpointDemo.pending else { return }
                                    startedDemo = true
                                    open = true
                                }
                                #endif
                        }
                    }
                }
            }
            .animation(reduceMotion ? nil : .easeOut(duration: 0.25), value: open)
            .onChange(of: visible) { if !visible { open = false } }
            .onChange(of: phase) { if phase == .background { open = false } }
            .onChange(of: model.path) { open = false }
            .onChange(of: model.tab) { open = false }
            .onChange(of: phase) { if phase == .active { model.pro.refresh() } }
    }
}

private struct AssistantWindow: View {
    @Environment(Planner.self) private var model
    @State private var session = AssistantSession()
    #if CHECKPOINT_PREVIEW && DEBUG && targetEnvironment(simulator)
    @State private var runningDemo = false
    #endif
    @State private var input = ""
    @State private var reviewHeight: CGFloat?
    @FocusState private var focused: Bool
    let close: () -> Void

    var body: some View {
        VStack(spacing: (session.proposal?.cards.count ?? 0) >= 3 ? 8 : 12) {
            Capsule().fill(Color.line).frame(width: 36, height: 4).padding(.top, 10)
                .frame(maxWidth: .infinity).contentShape(Rectangle())
                .gesture(DragGesture().onEnded { if $0.translation.height > 35 { close() } })
            HStack(spacing: 10) {
                Circle().fill(Color.action).frame(width: 12, height: 12)
                Text("Assistant").font(.type(.titleLg)).accessibilityAddTraits(.isHeader)
                Spacer()
                Button(action: close) { Image(systemName: "xmark").frame(width: 44, height: 44) }
                    .accessibilityLabel("Close Assistant").foregroundStyle(Color.muted)
            }
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    if let proposal = session.proposal {
                        if !proposal.request.isEmpty {
                            Text("“\(proposal.request)”").font(.type(.bodyMd)).lineSpacing(3)
                                .frame(maxWidth: .infinity, alignment: .leading).padding(14)
                                .background(Color.tray, in: RoundedRectangle(cornerRadius: 10))
                        }
                        if proposal.canApply {
                            changes(proposal)
                        } else {
                            Text(proposal.message).font(.type(.bodyMd)).lineSpacing(3)
                            if proposal.outcome == "refuse" { suggestions }
                        }
                    } else if let error = session.error {
                        Text(error).font(.type(.bodyMd))
                    } else {
                        #if CHECKPOINT_PREVIEW && DEBUG && targetEnvironment(simulator)
                        if session.busy {
                            ProgressView("Preparing preview…").accessibilityIdentifier("CheckpointBusy")
                        } else {
                            welcome
                        }
                        #else
                        welcome
                        #endif
                    }
                }.frame(maxWidth: .infinity, alignment: .leading)
                    .onGeometryChange(for: CGFloat.self) { ceil($0.size.height) } action: { reviewHeight = $0 }
            }
            .frame(maxHeight: reviewHeight ?? .infinity)
            .scrollBounceBehavior(.basedOnSize)
            .scrollDismissesKeyboard(.interactively)
            if let proposal = session.proposal, proposal.canApply {
                HStack(spacing: 16) {
                    Spacer(minLength: 0)
                    Button("Cancel", action: close).foregroundStyle(Color.muted).frame(minHeight: 44)
                    Button { if session.confirm(model: model) { close() } } label: {
                        Text(proposal.actionLabel).padding(.horizontal, 20).frame(minHeight: 44)
                            .foregroundStyle(proposal.needsReview ? Color.paper : .white)
                            .background(proposal.needsReview ? Color.ink : Color.action, in: Capsule())
                    }.accessibilityIdentifier("ConfirmAssistant")
                        .disabled(!input.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || model.speech.isListening)
                }.font(.type(.labelLg))
            }
            if let message = model.speech.message { Text(message).font(.type(.bodySm)).foregroundStyle(Color.muted) }
            composer
                #if CHECKPOINT_PREVIEW && DEBUG && targetEnvironment(simulator)
                .disabled(session.busy)
                #endif
        }
        .padding(.horizontal, 20).padding(.bottom, 10)
        .background { UnevenRoundedRectangle(topLeadingRadius: 14, topTrailingRadius: 14).fill(Color.sheet).ignoresSafeArea(edges: .bottom) }
        .foregroundStyle(Color.ink).tint(.blueInk)
        .accessibilityAddTraits(.isModal)
        .accessibilityAction(.escape, close)
        #if CHECKPOINT_PREVIEW && DEBUG && targetEnvironment(simulator)
        .onChange(of: session.busy) { _, busy in
            if model.usesCheckpoint && !busy && session.error == nil { input = "" }
        }
        .disabled(runningDemo)
        .task {
            guard model.usesCheckpoint, CheckpointDemo.pending else { return }
            CheckpointDemo.started = true
            runningDemo = true
            defer { runningDemo = false }
            await runCheckpointDemo()
        }
        #endif
        .onDisappear {
            model.speech.stop()
            model.store.assistantCancel()
            session.reset()
        }
    }

    @ViewBuilder private var welcome: some View {
        Text("What would you like to change?").font(.head(24))
        suggestions
    }

    private func changes(_ proposal: AssistantProposal) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(proposal.countLabel + (proposal.needsReview ? " · Needs your OK" : ""))
                .sectionLabel().padding(.bottom, 4)
            ForEach(proposal.cards.indices, id: \.self) { i in
                let card = proposal.cards[i]
                HStack(alignment: card.items.isEmpty ? .center : .top, spacing: 10) {
                    Image(systemName: card.symbol).foregroundStyle(Color.muted).frame(width: 20)
                    VStack(alignment: .leading, spacing: 4) {
                        Text(card.title).font(.type(.labelLg))
                        if !card.meta.isEmpty { Text(card.meta).font(.type(.bodySm)).foregroundStyle(Color.muted) }
                        if !card.items.isEmpty {
                            Text(card.items.joined(separator: ", ")).font(.type(.bodySm))
                                .foregroundStyle(Color.muted).lineSpacing(3)
                        }
                    }
                    Spacer(minLength: 0)
                    Button { session.drop(i, model: model) } label: {
                        Image(systemName: "xmark").frame(width: 44, height: 44)
                    }.foregroundStyle(Color.muted).accessibilityLabel("Remove \(card.title)")
                }.padding(.vertical, 8).padding(.leading, 12).padding(.trailing, 4)
                    .overlay(RoundedRectangle(cornerRadius: 10).strokeBorder(Color.line))
            }
            if proposal.trashCount > 0 {
                Label("They stay in Recently Deleted for 30 days.", systemImage: "clock.arrow.circlepath")
                    .font(.type(.bodySm)).foregroundStyle(Color.muted).padding(.top, 6)
            }
        }
    }

    private var suggestions: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Try").sectionLabel()
            suggestion("Remind me to drink water at 4 PM")
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) {
                    suggestion("Log 2 glasses of water").fixedSize()
                    suggestion("Block 30 min to rest today").fixedSize()
                }
                VStack(alignment: .leading, spacing: 8) {
                    suggestion("Log 2 glasses of water")
                    suggestion("Block 30 min to rest today")
                }
            }
        }
    }

    private func suggestion(_ text: String) -> some View {
        Button { submit(text) } label: {
            Text(text).font(.type(.bodySm)).multilineTextAlignment(.leading)
                .padding(.horizontal, 12).padding(.vertical, 9).background(Color.tray, in: Capsule())
                .frame(minHeight: 44)
        }.foregroundStyle(Color.ink)
    }

    private var composer: some View {
        HStack(spacing: 0) {
            TextField("Ask Daylight…", text: $input, prompt: Text("Ask Daylight…").foregroundStyle(Color.muted), axis: .vertical)
                .lineLimit(1...3).padding(.leading, 16).accessibilityIdentifier("AssistantInput")
            if model.speech.isAvailable {
                Button {
                    if model.speech.isListening { model.speech.stop() }
                    else { _Concurrency.Task { await model.speech.start { input = $0 } } }
                } label: {
                    Image(systemName: model.speech.isListening ? "stop.fill" : "mic").frame(width: 44, height: 44)
                }.foregroundStyle(Color.muted).accessibilityLabel(model.speech.isListening ? "Stop listening" : "Dictate request")
            }
            let empty = input.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            Button { submit(input) } label: {
                Image(systemName: "arrow.up").font(.system(size: 17, weight: .semibold))
                    .foregroundStyle(empty ? Color.muted : .white).frame(width: 36, height: 36)
                    .background(empty ? Color.line : Color.action, in: Circle()).frame(width: 44, height: 44)
            }
            .disabled(empty)
            .accessibilityLabel("Send request")
        }.padding(2).background(Color.tray, in: Capsule()).font(.type(.bodyMd))
            .focused($focused)
    }

    private func submit(_ text: String) {
        model.speech.stop()
        focused = false
        #if CHECKPOINT_PREVIEW && DEBUG && targetEnvironment(simulator)
        input = model.usesCheckpoint ? text : ""
        #else
        input = ""
        #endif
        session.ask(text, model: model)
    }
}

#if CHECKPOINT_PREVIEW && DEBUG && targetEnvironment(simulator)
private extension AssistantWindow {
    func runCheckpointDemo() async {
        defer {
            model.store.assistantCancel()
            session.reset()
        }
        do {
            let requests = try CheckpointDemo.prompts()
            for (index, request) in requests.enumerated() {
                try _Concurrency.Task.checkCancellation()
                guard model.usesCheckpoint, model.pro.available else {
                    CheckpointDemo.stream("Stopped · Preview unavailable")
                    return
                }
                CheckpointDemo.stream("\(index + 1)/\(requests.count) \(request)")
                submit(request)
                let deadline = ContinuousClock.now.advanced(by: .seconds(120))
                while session.busy {
                    guard ContinuousClock.now < deadline else {
                        CheckpointDemo.stream("Preview timed out")
                        return
                    }
                    try await _Concurrency.Task.sleep(for: .milliseconds(50))
                }
                if let preview = session.proposal {
                    var parts = [preview.outcome]
                    if !preview.message.isEmpty { parts.append(preview.message) }
                    for card in preview.cards {
                        var detail = card.title
                        if !card.meta.isEmpty { detail += " (\(card.meta))" }
                        if !card.items.isEmpty { detail += " [\(card.items.joined(separator: ", "))]" }
                        parts.append(detail)
                    }
                    if preview.needsReview { parts.append(preview.actionLabel) }
                    CheckpointDemo.stream(parts.joined(separator: " · "))
                } else {
                    CheckpointDemo.stream(session.error ?? "No preview")
                }
                // Keep the review visible briefly and discard it without applying any changes.
                try await _Concurrency.Task.sleep(for: .milliseconds(500))
                model.store.assistantCancel()
                session.reset()
            }
            CheckpointDemo.stream("Finished \(requests.count) requests")
        } catch {
            CheckpointDemo.stream("Stopped · \(error.localizedDescription)")
        }
    }
}
#endif
