import SwiftUI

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
    /// A screen to open: at once for a `navigate` reply, after the changes apply for a `propose` one.
    struct Destination: Decodable, Equatable {
        let screen, id, period, date: String
    }
    let outcome, message, request: String
    let requiresConfirmation: Bool
    let cards: [Card]
    let destination: Destination?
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
    /// The request being answered; the window shows it with a working state until the reply comes.
    private(set) var asking: String?
    /// A short line shown with a reply the device answered instead of the server ("Offline · handled on this device").
    private(set) var notice: String?
    @ObservationIgnored private var ticket = 0

    var working: Bool { asking != nil }

    func reset() {
        proposal = nil
        raw = nil
        error = nil
        notice = nil
        asking = nil
        ticket += 1
    }

    private func present(_ json: String) {
        guard let response = try? JSONDecoder().decode(AssistantProposal.self, from: Data(json.utf8)) else {
            error = "Couldn’t prepare a preview. Please try again."
            return
        }
        proposal = response
        raw = response.canApply ? json : nil
    }

    func ask(_ input: String, model: Planner) async {
        let request = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard model.pro.available, !request.isEmpty, !working else { return }
        reset()
        let current = ticket
        asking = request
        let reply = await model.assistant.answer(request)
        // Closed, reset or asked again meanwhile: this answer is no longer wanted.
        guard current == ticket else { return }
        asking = nil
        guard model.pro.available else { return }
        if reply.fromDevice { notice = reply.notice }
        present(reply.preview)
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
    @State private var input = ""
    @State private var reviewHeight: CGFloat?
    @State private var focused = false
    /// A request held back until the one-time privacy notice is answered.
    @State private var held: String?
    let close: () -> Void

    var body: some View {
        VStack(spacing: (session.proposal?.cards.count ?? 0) >= 3 ? 8 : 12) {
            Capsule().fill(Color.line).frame(width: 36, height: 4).padding(.top, 10)
                .frame(maxWidth: .infinity).contentShape(Rectangle())
                .gesture(DragGesture().onEnded { if $0.translation.height > 35 { close() } })
            HStack(spacing: 10) {
                title
                Spacer(minLength: 0)
                closeButton
            }
            AssistantTierPicker()
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    if let request = session.asking {
                        Text("“\(request)”").font(.type(.bodyMd)).lineSpacing(3)
                            .frame(maxWidth: .infinity, alignment: .leading).padding(14)
                            .background(Color.tray, in: RoundedRectangle(cornerRadius: 10))
                        HStack(spacing: 10) {
                            ProgressView().tint(Color.muted)
                            Text("Working on it…").font(.type(.bodyMd)).foregroundStyle(Color.muted)
                        }
                        .accessibilityElement(children: .combine)
                        .accessibilityIdentifier("AssistantWorking")
                    } else if let proposal = session.proposal {
                        if !proposal.request.isEmpty {
                            Text("“\(proposal.request)”").font(.type(.bodyMd)).lineSpacing(3)
                                .frame(maxWidth: .infinity, alignment: .leading).padding(14)
                                .background(Color.tray, in: RoundedRectangle(cornerRadius: 10))
                        }
                        if proposal.canApply {
                            changes(proposal)
                            // A large job comes in batches; the line says so ("Want me to add the rest?").
                            if !proposal.message.isEmpty {
                                Text(proposal.message).font(.type(.bodyMd)).lineSpacing(3)
                            }
                        } else {
                            Text(proposal.message).font(.type(.bodyMd)).lineSpacing(3)
                            if proposal.outcome == "refuse" { suggestions }
                        }
                    } else if let error = session.error {
                        Text(error).font(.type(.bodyMd))
                    } else {
                        Text("What would you like to change?").font(.head(24))
                        suggestions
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
                    Button {
                        let destination = proposal.destination
                        if session.confirm(model: model) {
                            close()
                            if let destination { model.open(destination) }
                        }
                    } label: {
                        Text(proposal.actionLabel).padding(.horizontal, 20).frame(minHeight: 44)
                            .foregroundStyle(proposal.needsReview ? Color.paper : .white)
                            .background(proposal.needsReview ? Color.ink : Color.action, in: Capsule())
                    }.accessibilityIdentifier("ConfirmAssistant")
                        .disabled(!input.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || model.speech.isListening)
                }.font(.type(.labelLg))
            }
            if let message = model.speech.message { Text(message).font(.type(.bodySm)).foregroundStyle(Color.muted) }
            if model.speech.denied { OpenSettingsButton() }
            if let notice = session.notice {
                Label(notice, systemImage: "wifi.slash").font(.type(.bodySm)).foregroundStyle(Color.muted)
                    .frame(maxWidth: .infinity, alignment: .leading).padding(.leading, 4)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel("Offline. Handled on this device.")
                    .accessibilityIdentifier("AssistantNotice")
            }
            composer
            let used = AssistantRequestLimit.length(input)
            if used >= requestLimit - 50 {
                Text("\(used)/\(requestLimit)").font(.type(.bodySm)).monospacedDigit()
                    .foregroundStyle(used >= requestLimit ? Color.signal : Color.muted)
                    .frame(maxWidth: .infinity, alignment: .trailing).padding(.trailing, 16)
                    .accessibilityLabel("\(used) of \(requestLimit) characters")
            }
        }
        .padding(.horizontal, 20).padding(.bottom, 10)
        .background { UnevenRoundedRectangle(topLeadingRadius: 14, topTrailingRadius: 14).fill(Color.sheet).ignoresSafeArea(edges: .bottom) }
        .foregroundStyle(Color.ink).tint(.blueInk)
        .accessibilityAddTraits(.isModal)
        .accessibilityAction(.escape, close)
        .onDisappear {
            model.speech.stop()
            model.store.assistantCancel()
            session.reset()
        }
        .task { await model.assistant.refresh() }
        .sheet(isPresented: Binding(get: { held != nil }, set: { if !$0 { held = nil } })) {
            AssistantPrivacyNotice { useServer in
                model.assistant.setConsent(useServer)
                let request = held
                held = nil
                if let request { send(request) }
                if useServer { _Concurrency.Task { await model.assistant.refresh() } }
            }
        }
    }

    private var title: some View {
        HStack(spacing: 10) {
            Circle().fill(Color.action).frame(width: 12, height: 12)
            Text("Assistant").font(.type(.titleLg)).accessibilityAddTraits(.isHeader)
        }.fixedSize()
    }

    private var closeButton: some View {
        Button(action: close) { Image(systemName: "xmark").frame(width: 44, height: 44) }
            .accessibilityLabel("Close Assistant").foregroundStyle(Color.muted)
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
        }.foregroundStyle(Color.ink).disabled(session.working)
    }

    /// Follows the chosen option (Flash 300, Think 1,000 characters); reading the host keeps the view in step.
    private var requestLimit: Int { model.assistant.requestLimit }

    private var composer: some View {
        HStack(spacing: 0) {
            RequestField(text: $input, focused: $focused, placeholder: "Ask Daylight…", limit: requestLimit)
                .padding(.leading, 16)
            if model.speech.isAvailable {
                Button {
                    if model.speech.isListening { model.speech.stop() }
                    else { _Concurrency.Task { await model.speech.start { input = AssistantRequestLimit.clamp($0, limit: requestLimit) } } }
                } label: {
                    Image(systemName: model.speech.isListening ? "stop.fill" : "mic").frame(width: 44, height: 44)
                }.foregroundStyle(Color.muted).accessibilityLabel(model.speech.isListening ? "Stop listening" : "Dictate request")
            }
            let blocked = input.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                || AssistantRequestLimit.length(input) > requestLimit || session.working
            Button { submit(input) } label: {
                Image(systemName: "arrow.up").font(.system(size: 17, weight: .semibold))
                    .foregroundStyle(blocked ? Color.muted : .white).frame(width: 36, height: 36)
                    .background(blocked ? Color.line : Color.action, in: Circle()).frame(width: 44, height: 44)
            }
            .disabled(blocked)
            .accessibilityLabel("Send request")
        }.padding(2).background(Color.tray, in: Capsule()).font(.type(.bodyMd))
    }

    private func submit(_ text: String) {
        model.speech.stop()
        focused = false
        let request = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !request.isEmpty, !session.working else { return }
        // Before anything could reach the server, say once what is sent. The text stays in the field until then.
        if model.assistant.needsNotice { held = request; return }
        send(request)
    }

    private func send(_ request: String) {
        input = ""
        _Concurrency.Task {
            await session.ask(request, model: model)
            openIfNavigating()
        }
    }

    /// A reply that only navigates needs no review: close the sheet and open the screen.
    /// The sheet closes itself on a tab or page change, but not when the screen is already showing.
    private func openIfNavigating() {
        guard let proposal = session.proposal, proposal.outcome == "navigate", let destination = proposal.destination else { return }
        session.reset()
        close()
        model.open(destination)
    }
}

/// Flash / Think, at the top of the assistant window (the only place the model is picked).
/// Think stays disabled, marked "Coming soon", until the server says it serves it.
struct AssistantTierPicker: View {
    @Environment(Planner.self) private var model

    var body: some View {
        HStack(spacing: 2) {
            ForEach(AssistantHost.tiers, id: \.self) { segment($0) }
        }
        // Both segments as tall as the taller one (Think + "Coming soon" stack at large text sizes).
        .fixedSize(horizontal: false, vertical: true)
        .padding(2)
        .background(Color.tray, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Assistant model")
        .accessibilityIdentifier("AssistantTierPicker")
    }

    private func segment(_ tier: AssistantHost.Tier) -> some View {
        let host = model.assistant
        let selected = host.tier == tier
        let open = host.isAvailable(tier)
        return Button { host.select(tier) } label: {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 6) { name(tier, open) }
                VStack(spacing: 0) { name(tier, open) }
            }
            .foregroundStyle(selected ? Color.blueInk : Color.muted)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .frame(minHeight: 40)
            .padding(.vertical, 2)
            .background {
                // Wash + blue ink reads as "chosen" in Light and Dark alike (a white pill vanishes on Dark trays).
                if selected {
                    let shape = RoundedRectangle(cornerRadius: 20, style: .continuous)
                    shape.fill(Color.wash).overlay(shape.strokeBorder(Color.blueInk.opacity(0.35)))
                }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(!open && !selected)
        .accessibilityLabel(open ? tier.label : "\(tier.label), coming soon")
        .accessibilityAddTraits(selected ? .isSelected : [])
        .accessibilityIdentifier("AssistantTier.\(tier.id)")
    }

    @ViewBuilder private func name(_ tier: AssistantHost.Tier, _ open: Bool) -> some View {
        Text(tier.label).font(.type(.labelLg)).lineLimit(1)
        if !open { Text("Coming soon").font(.type(.labelSm)).lineLimit(1).minimumScaleFactor(0.5) }
    }
}

/// Shown once, before the first request that could reach the Daylight server.
private struct AssistantPrivacyNotice: View {
    @Environment(\.dynamicTypeSize) private var typeSize
    /// The icon column grows with the text, so a large glyph never runs into its heading.
    @ScaledMetric(relativeTo: .callout) private var iconWidth: CGFloat = 22
    let choose: (Bool) -> Void

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                Text("Use the Daylight server?").font(.type(.headlineSm)).accessibilityAddTraits(.isHeader)
                    .fixedSize(horizontal: false, vertical: true)
                point("arrow.up.circle", "What is sent",
                      "Your request and the related public tasks it needs, to the Daylight assistant server.")
                point("lock", "What is never sent", "Private lists, tasks and trackers stay on this device.")
                point("gearshape", "Your choice", "Turn it off anytime in Settings, under Assistant.")
                VStack(spacing: 10) {
                    Button { choose(true) } label: {
                        Text("Use Daylight server").font(.type(.labelLg)).foregroundStyle(.white)
                            .frame(maxWidth: .infinity, minHeight: 48)
                            .background(Color.action, in: Capsule())
                    }
                    .accessibilityIdentifier("UseDaylightServer")
                    Button { choose(false) } label: {
                        Text("Keep on this device").font(.type(.labelLg)).foregroundStyle(Color.ink)
                            .frame(maxWidth: .infinity, minHeight: 48)
                            .background(Color.tray, in: Capsule())
                    }
                    .accessibilityIdentifier("KeepOnDevice")
                }
                .padding(.top, 4)
            }
            .padding(.horizontal, 24).padding(.top, 28).padding(.bottom, 16)
        }
        .scrollBounceBehavior(.basedOnSize)
        .foregroundStyle(Color.ink)
        .background(Color.sheet)
        // At accessibility sizes the whole notice (and both choices) needs the full height.
        .presentationDetents(typeSize.isAccessibilitySize ? [.large] : [.medium, .large])
        .presentationDragIndicator(.visible)
        .presentationBackground(Color.sheet)
    }

    private func point(_ symbol: String, _ title: LocalizedStringKey, _ detail: LocalizedStringKey) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 12) {
            Image(systemName: symbol).foregroundStyle(Color.blueInk).frame(width: iconWidth).accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.type(.labelLg))
                Text(detail).font(.type(.bodyMd)).foregroundStyle(Color.muted).lineSpacing(2)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .accessibilityElement(children: .combine)
    }
}

/// The assistant's request field. A UITextView, because it can refuse an edit before it lands:
/// typing stops at [limit] characters and a paste keeps only what fits. SwiftUI's multi-line
/// TextField keeps showing characters even after its binding is set back.
private struct RequestField: UIViewRepresentable {
    @Binding var text: String
    @Binding var focused: Bool
    let placeholder: String
    let limit: Int
    private static let maxLines: CGFloat = 3
    private static let inset = UIEdgeInsets(top: 9, left: 0, bottom: 9, right: 0)

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> UITextView {
        let view = UITextView()
        view.delegate = context.coordinator
        view.font = UIFontMetrics(forTextStyle: .subheadline)
            .scaledFont(for: UIFont(name: DaylightFonts.body, size: TypeToken.bodyMd.size) ?? .preferredFont(forTextStyle: .subheadline))
        view.adjustsFontForContentSizeCategory = true
        view.textColor = UIColor(Color.ink)
        view.backgroundColor = .clear
        view.textContainerInset = Self.inset
        view.textContainer.lineFragmentPadding = 0
        view.isScrollEnabled = false
        view.accessibilityIdentifier = "AssistantInput"
        view.accessibilityLabel = placeholder
        view.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        let hint = UILabel()
        hint.text = placeholder
        hint.font = view.font
        hint.adjustsFontForContentSizeCategory = true
        hint.textColor = UIColor(Color.muted)
        hint.isAccessibilityElement = false
        hint.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(hint)
        NSLayoutConstraint.activate([
            hint.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            hint.topAnchor.constraint(equalTo: view.topAnchor, constant: Self.inset.top),
            // Stays inside the field (truncating) instead of running under the mic and send buttons.
            hint.widthAnchor.constraint(lessThanOrEqualTo: view.frameLayoutGuide.widthAnchor),
        ])
        context.coordinator.hint = hint
        return view
    }

    func updateUIView(_ view: UITextView, context: Context) {
        context.coordinator.parent = self
        if view.text != text { view.text = text }
        context.coordinator.hint?.isHidden = !text.isEmpty
        if !focused && view.isFirstResponder { view.resignFirstResponder() }
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView view: UITextView, context: Context) -> CGSize? {
        guard let width = proposal.width, width > 0 else { return nil }
        let line = view.font?.lineHeight ?? 20
        let most = line * Self.maxLines + Self.inset.top + Self.inset.bottom
        let fitted = view.sizeThatFits(CGSize(width: width, height: .greatestFiniteMagnitude)).height
        view.isScrollEnabled = fitted > most
        return CGSize(width: width, height: min(fitted, most))
    }

    final class Coordinator: NSObject, UITextViewDelegate {
        var parent: RequestField
        weak var hint: UILabel?
        init(_ parent: RequestField) { self.parent = parent }

        func textView(_ view: UITextView, shouldChangeTextIn range: NSRange, replacementText replacement: String) -> Bool {
            guard let current = view.text, let swapped = Range(range, in: current) else { return true }
            let result = current.replacingCharacters(in: swapped, with: replacement)
            // Counted raw (spaces included) so the field never holds more than the limit; the shared
            // check trims, so anything that fits here also passes it.
            if result.unicodeScalars.count <= parent.limit { return true }
            // Over the limit: insert only the part of a paste that still fits, then refuse the rest.
            let kept = current.replacingCharacters(in: swapped, with: "")
            let room = parent.limit - kept.unicodeScalars.count
            guard room > 0, replacement.count > 1 else { return false }
            var fitting = ""
            for character in replacement {
                guard fitting.unicodeScalars.count + character.unicodeScalars.count <= room else { break }
                fitting.append(character)
            }
            guard !fitting.isEmpty, let start = view.position(from: view.beginningOfDocument, offset: range.location),
                  let end = view.position(from: start, offset: range.length),
                  let span = view.textRange(from: start, to: end) else { return false }
            view.replace(span, withText: fitting)
            textViewDidChange(view)
            return false
        }

        func textViewDidChange(_ view: UITextView) {
            parent.text = view.text
            hint?.isHidden = !view.text.isEmpty
        }
        func textViewDidBeginEditing(_ view: UITextView) { parent.focused = true }
        func textViewDidEndEditing(_ view: UITextView) { parent.focused = false }
    }
}
