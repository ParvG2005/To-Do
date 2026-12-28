import SwiftUI

/// The block being moved or resized on the timeline. Nothing is saved until it is dropped.
@Observable @MainActor final class BlockDrag {
    private(set) var event: PlanEvent?
    /// The day of the timeline it was picked up from.
    private(set) var day = ""
    private(set) var resizing = false
    /// How far the finger has moved down the timeline, in points.
    private(set) var shift: CGFloat = 0
    /// The new start, as minutes away from the old one, and the new length. Both in quarter hours.
    private(set) var minutes = 0
    private(set) var length = 0
    /// True while the finger is in the lower part of the window, so that the preview goes above it.
    private(set) var low = false
    @ObservationIgnored private var clock = 0
    @ObservationIgnored private var hour: CGFloat = 1
    @ObservationIgnored private var origin: CGFloat = 0
    /// True from the hold until just after the finger lifts, when the button under it would still open or complete the task.
    @ObservationIgnored private(set) var holding = false
    private func letGo() { Task { try? await Task.sleep(for: .milliseconds(100)); if event == nil { holding = false } } }
    var changed: Bool { event.map { minutes != 0 || length != $0.block?.durationMin } == true }

    /// `clock` is the minute of `day` where its card starts, `hour` how tall an hour is, and `y` where the finger is.
    func begin(_ event: PlanEvent, day: String, clock: Int, edge: Bool, hour: CGFloat, y: CGFloat) {
        self.day = day; self.clock = clock; self.hour = hour
        resizing = edge; origin = y; shift = 0; minutes = 0
        length = event.block?.durationMin ?? 0
        self.event = event
        holding = true
    }
    func track(_ y: CGFloat) {
        guard let event else { return }
        shift = y - origin
        let moved = shift * 60 / hour, whole = event.block?.durationMin ?? 0
        func quarters(_ value: CGFloat) -> Int { Int((value / 15).rounded()) * 15 }
        // A few points either way are not a change, even for work that starts off the quarter hour.
        if abs(moved) < 7.5 { minutes = 0; length = whole }
        else if resizing { length = max(15, quarters(CGFloat(whole) + moved)) }
        else { minutes = min(1425, max(0, quarters(CGFloat(clock) + moved))) - clock }
    }
    /// `y` and `height` of the window. It changes back a little higher up, so it doesn't flicker around one line.
    func place(_ y: CGFloat, in height: CGFloat) {
        let now = y > height * (low ? 0.4 : 0.46)
        if low != now { low = now }
    }
    func cancel() { event = nil; shift = 0; letGo() }
    /// Work that goes on after midnight ends on another day, so only its start can be dragged here.
    static func resizes(_ event: PlanEvent, at y: CGFloat, in height: CGFloat) -> Bool {
        let whole = event.segmentEnd.map { $0 == Int64((event.blockEnd ?? .distantPast).timeIntervalSince1970 * 1000) } ?? true
        return whole && y > height - min(24, height / 3)
    }
}

/// Where the work would go, the load of each day it touches, and what would be wrong with it. Shown during a drag,
/// at the top or the bottom of the page, whichever the finger is away from.
struct DragPreview: View {
    @Environment(Planner.self) var model
    let top: Bool
    @State private var move: MovePreview?
    var body: some View {
        let format = model.state.settings.timeFormat
        if model.drag.low != top {}
        else if let event = model.drag.event {
            let drag = model.drag, at = event.start.localDate, start = at.at(minute: at.minuteOfDay + drag.minutes)
            let end = start.addingTimeInterval(Double(drag.length) * 60)
            panel(event, model.moveOf(event, to: drag.minutes == 0 ? nil : start, minutes: drag.length)) {
                LengthText("\(Dates.clock(start, format))–\(Dates.clock(end, format)) · \(drag.length.durationLabel)").font(.type(.titleMd)).monospacedDigit()
            }
        } else if let carried = model.carried, let to = model.over, let days = Dates.between(carried.from, to), days != 0 {
            let start = model.start(carried.event, days: days)
            panel(carried.event, model.moveOf(carried.event, to: start)) {
                Text(model.state.item(carried.event.taskId)?.title ?? "").font(.type(.labelLg)).foregroundStyle(Color.blueInk).lineLimit(1)
                Text(start.label("EEE d MMM") + (carried.event.block?.time == nil ? "" : " " + Dates.clock(start, format))).font(.type(.titleMd))
            }
        }
    }
    private func panel<Title: View>(_ event: PlanEvent, _ request: MoveRequest, @ViewBuilder _ title: () -> Title) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            title()
            if let move { MoveFacts(move: move, deadline: model.deadline(of: event)) }
        }.foregroundStyle(Color.ink).padding(.horizontal, 14).padding(.vertical, 10).frame(maxWidth: .infinity, alignment: .leading).surface()
            .shadow(color: .black.opacity(0.12), radius: 10, y: 3)
            .padding(.horizontal, 20).padding(.vertical, 8).allowsHitTesting(false)
            .accessibilityElement(children: .combine).accessibilityIdentifier("MovePreview")
            .onChange(of: request, initial: true) { move = model.previewMove(request) ?? move }
            .onDisappear { move = nil }
    }
}

/// Hold to pick a block up; hold near its lower edge to change its length. Letting go without moving opens its menu.
/// UIKit, because a SwiftUI hold inside a scroll view would also stop the page from scrolling.
struct HoldArea: UIViewRepresentable {
    /// Where a block can be held: its card without the options button. `clock` is the minute of the day it starts at.
    struct Card { let event: PlanEvent; let frame: CGRect; let clock: Int }
    let day: String
    let hour: CGFloat
    let cards: [Card]
    let drag: BlockDrag
    let drop: (PlanEvent, Int?, Int?) -> Void
    let menu: (PlanEvent) -> Void

    func makeUIView(context: Context) -> Area { let view = Area(); view.area = self; return view }
    func updateUIView(_ view: Area, context: Context) { view.area = self }
    static func dismantleUIView(_ view: Area, coordinator: ()) { view.detach() }

    final class Area: UIView, UIGestureRecognizerDelegate {
        var area: HoldArea?
        private lazy var hold: UILongPressGestureRecognizer = {
            let hold = UILongPressGestureRecognizer(target: self, action: #selector(held))
            hold.minimumPressDuration = 0.4
            hold.delegate = self
            return hold
        }()
        private weak var page: UIScrollView?
        private var link: CADisplayLink?
        private var from = CGPoint.zero
        private var moved = false
        private let tick = UISelectionFeedbackGenerator()

        override init(frame: CGRect) { super.init(frame: frame); isUserInteractionEnabled = false }
        required init?(coder: NSCoder) { nil }
        override func didMoveToWindow() {
            super.didMoveToWindow()
            if window == nil { detach() } else { attach() }
        }
        private func attach() {
            var parent = superview
            while let view = parent, !(view is UIScrollView) { parent = view.superview }
            guard page == nil, let scroll = parent as? UIScrollView else { return }
            page = scroll
            scroll.addGestureRecognizer(hold)
        }
        func detach() {
            stop()
            if area?.drag.event != nil, hold.state == .changed || hold.state == .began { area?.drag.cancel() }
            page?.removeGestureRecognizer(hold)
            page = nil
        }
        private func card(_ point: CGPoint) -> Card? {
            area?.cards.last { $0.event.movable && $0.frame.contains(point) }
        }
        override func gestureRecognizerShouldBegin(_ recognizer: UIGestureRecognizer) -> Bool {
            recognizer !== hold || (!UIAccessibility.isVoiceOverRunning && card(hold.location(in: self)) != nil)
        }
        /// A button under the finger is already following it, so the hold has to be let in beside it.
        func gestureRecognizer(_ recognizer: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool {
            recognizer === hold && other !== page?.panGestureRecognizer
        }
        @objc private func held() {
            guard let area else { return }
            let point = hold.location(in: self)
            switch hold.state {
            case .began:
                guard let card = card(point) else { return }
                UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                tick.prepare()
                place()
                from = point; moved = false
                area.drag.begin(card.event, day: area.day, clock: card.clock, edge: BlockDrag.resizes(card.event, at: point.y - card.frame.minY, in: card.frame.height),
                                hour: area.hour, y: point.y)
            case .changed:
                if !moved, hypot(point.x - from.x, point.y - from.y) > 8 { moved = true }
                if moved { track(); pull() }
            case .ended:
                stop()
                guard let event = area.drag.event else { return }
                let minutes = area.drag.resizing ? nil : area.drag.minutes, length = area.drag.resizing ? area.drag.length : nil
                let changed = area.drag.changed
                area.drag.cancel()
                if !moved { area.menu(event) } else if changed { area.drop(event, minutes, length) }
            default:
                stop()
                area.drag.cancel()
            }
        }
        private func track() {
            guard let drag = area?.drag else { return }
            let before = (drag.minutes, drag.length)
            drag.track(hold.location(in: self).y)
            place()
            if before != (drag.minutes, drag.length) { tick.selectionChanged() }
        }
        private func place() {
            if let window { area?.drag.place(hold.location(in: window).y, in: window.bounds.height) }
        }
        /// Near the top or the bottom of the page the page scrolls along, faster the closer the finger is.
        private func pull() {
            if speed() == 0 { stop() }
            else if link == nil {
                link = CADisplayLink(target: self, selector: #selector(scroll))
                link?.add(to: .main, forMode: .common)
            }
        }
        private func speed() -> CGFloat {
            guard let page, let shift = area?.drag.shift else { return 0 }
            let y = hold.location(in: page).y - page.contentOffset.y, edge: CGFloat = 70
            let top = page.adjustedContentInset.top + edge
            let bottom = page.bounds.height - page.adjustedContentInset.bottom - edge
            if shift < 0, y < top { return max(-12, (y - top) / 6) }
            if shift > 0, y > bottom { return min(12, (y - bottom) / 6) }
            return 0
        }
        @objc private func scroll() {
            guard let page, area?.drag.event != nil else { return stop() }
            let inset = page.adjustedContentInset
            let last = max(-inset.top, page.contentSize.height + inset.bottom - page.bounds.height)
            let y = min(last, max(-inset.top, page.contentOffset.y + speed()))
            guard speed() != 0, y != page.contentOffset.y else { return stop() }
            page.contentOffset.y = y
            track()
        }
        private func stop() { link?.invalidate(); link = nil }
    }
}
