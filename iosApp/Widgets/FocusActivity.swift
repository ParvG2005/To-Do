import ActivityKit
import SwiftUI
import WidgetKit

/// The Focus session on the Lock Screen and in the Dynamic Island.
struct FocusLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: FocusAttributes.self) { context in
            FocusCard(session: context.attributes.session, state: context.state, over: context.over)
        } dynamicIsland: { context in
            let colors = WidgetPalette("dark", .dark), state = context.state, over = context.over
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    FocusTitle(state: state, over: over).foregroundStyle(colors.ink).padding(.leading, 6)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    if !over { FocusClockFace(state: state, size: 28).foregroundStyle(colors.ink).frame(maxWidth: 110, alignment: .trailing).padding(.trailing, 6) }
                }
                DynamicIslandExpandedRegion(.bottom) {
                    FocusActions(session: context.attributes.session, state: state, over: over, colors: colors).padding(.top, 4)
                }
            } compactLeading: {
                Image(systemName: state.symbol(over)).foregroundStyle(colors.blue).accessibilityLabel(state.name(over))
            } compactTrailing: {
                if over { Text("Done").font(.widgetText(14, bold: true)).foregroundStyle(colors.blue) }
                else { FocusClockFace(state: state, size: 14).foregroundStyle(colors.ink).frame(maxWidth: 56, alignment: .trailing) }
            } minimal: {
                Image(systemName: state.symbol(over)).foregroundStyle(colors.blue).accessibilityLabel(state.name(over))
            }.widgetURL(URL(string: "daylight://focus")).keylineTint(colors.blue)
        }
    }
}
private extension ActivityViewContext<FocusAttributes> {
    /// The end of a timer comes while the app sleeps. The system then marks what it was sent as stale.
    var over: Bool { state.state == "over" || (isStale && state.end != nil) }
}
private extension FocusAttributes.ContentState {
    func symbol(_ over: Bool) -> String { over ? "checkmark" : state == "paused" ? "pause.fill" : timer ? "timer" : "stopwatch" }
    func name(_ over: Bool) -> String { over ? "Time is up" : state == "paused" ? "Focus, paused" : "Focus" }
}

private struct FocusTitle: View {
    let state: FocusAttributes.ContentState
    let over: Bool
    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(state.title ?? "Focus").font(.widgetText(16, bold: true)).lineLimit(2)
            Text(note).font(.widgetText(13)).lineLimit(1)
        }.minimumScaleFactor(0.8).frame(maxWidth: .infinity, alignment: .leading).accessibilityElement(children: .combine)
    }
    private var note: String {
        over ? "Time is up" : state.state == "paused" ? "Paused" : state.timer ? "Timer" : "Stopwatch"
    }
}
/// The system counts here, second by second.
private struct FocusClockFace: View {
    let state: FocusAttributes.ContentState
    let size: CGFloat
    var body: some View {
        Group {
            if state.state == "running", let from = state.from {
                if let end = state.end { Text(timerInterval: min(from, end)...end, countsDown: true) }
                else { Text(timerInterval: from...Date.distantFuture, countsDown: false) }
            } else { Text(state.face) }
        }.font(size > 20 ? .widgetNumber(size) : .widgetText(size, bold: true)).monospacedDigit().multilineTextAlignment(.trailing).lineLimit(1).minimumScaleFactor(0.6)
    }
}
private struct FocusActions: View {
    let session: String
    let state: FocusAttributes.ContentState
    let over: Bool
    let colors: WidgetPalette
    var body: some View {
        HStack(spacing: 10) {
            if over { button("more", "Add \(FocusSurface.more) min", false) }
            else if state.state == "paused" { button("resume", "Resume", true) }
            else { button("pause", "Pause", true) }
            button("finish", "Finish", over)
        }
    }
    private func button(_ action: String, _ name: String, _ main: Bool) -> some View {
        Button(intent: FocusButton(action, session)) {
            Text(name).font(.widgetText(15, bold: true)).lineLimit(1).minimumScaleFactor(0.7).foregroundStyle(main ? colors.sheet : colors.blue)
                .frame(maxWidth: .infinity, minHeight: 44).background(main ? colors.blue : colors.wash, in: Capsule())
        }.buttonStyle(.plain)
    }
}
private struct FocusCard: View {
    @Environment(\.colorScheme) private var scheme
    let session: String
    let state: FocusAttributes.ContentState
    let over: Bool
    var body: some View {
        let colors = WidgetPalette("system", scheme)
        VStack(spacing: 12) {
            HStack(spacing: 12) {
                FocusTitle(state: state, over: over)
                if !over { FocusClockFace(state: state, size: 34).frame(maxWidth: 150, alignment: .trailing) }
            }
            FocusActions(session: session, state: state, over: over, colors: colors)
        }.foregroundStyle(colors.ink).padding(16).activityBackgroundTint(colors.sheet).activitySystemActionForegroundColor(colors.ink)
            .widgetURL(URL(string: "daylight://focus"))
    }
}
