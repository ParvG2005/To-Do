import SwiftUI
import WidgetKit

struct NowNextEntry: TimelineEntry, Sendable {
    let date: Date
    let now: NowNext
    static var placeholder: Self {
        Self(date: .now, now: NowNext(appearance: "system", rows: [
            NowRow(id: "Now", detail: "until 11 AM", title: "Draft roadmap", route: "today"),
            NowRow(id: "Next", detail: "1:30 PM", title: "Call dentist", route: "today")
        ], until: .distantFuture))
    }
}
struct NowNextProvider: TimelineProvider {
    func placeholder(in context: Context) -> NowNextEntry { .placeholder }
    func getSnapshot(in context: Context, completion: @escaping @Sendable (NowNextEntry) -> Void) {
        if context.isPreview { completion(.placeholder) } else { Task { completion(await read()) } }
    }
    func getTimeline(in context: Context, completion: @escaping @Sendable (Timeline<NowNextEntry>) -> Void) {
        Task {
            let entry = await read()
            // Read again when the first of what is shown stops being true.
            completion(Timeline(entries: [entry], policy: .after(entry.now.until)))
        }
    }
    private func read() async -> NowNextEntry {
        let now = Date.now
        return NowNextEntry(date: now, now: (try? await SurfaceBridge.nowNext(at: now)) ?? .empty(now))
    }
}
struct NowNextWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "Daylight.NowNext", provider: NowNextProvider()) { NowNextView(entry: $0) }
            .configurationDisplayName("Now & Next")
            .description("See what is planned now and next, and a running Focus session.")
            .supportedFamilies([.systemSmall, .systemMedium, .accessoryRectangular])
    }
}

struct NowNextView: View {
    let entry: NowNextEntry
    @Environment(\.widgetFamily) private var family
    @Environment(\.colorScheme) private var scheme
    private var colors: WidgetPalette { WidgetPalette(entry.now.appearance, scheme) }
    private var lockScreen: Bool { family == .accessoryRectangular }
    /// The session, then what is now, then what is next: a small place keeps the first ones.
    private var rows: ArraySlice<NowRow> { entry.now.rows.prefix(lockScreen ? 1 : family == .systemMedium ? 3 : 2) }
    var body: some View {
        VStack(alignment: .leading, spacing: lockScreen ? 0 : 10) {
            if rows.isEmpty {
                Text("Nothing planned next").font(lockScreen ? .headline : .widgetText(15, bold: true)).foregroundStyle(lockScreen ? Color.primary : colors.muted)
            }
            ForEach(rows) { row in
                // Only a wide widget can have more than one place to tap.
                if family == .systemMedium, let url = row.url { Link(destination: url) { line(row) } } else { line(row) }
            }
        }.frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
            .widgetURL(rows.first?.url ?? URL(string: "daylight://today"))
            .containerBackground(for: .widget) { colors.sheet }
    }
    private func line(_ row: NowRow) -> some View {
        VStack(alignment: .leading, spacing: 1) {
            HStack(spacing: 4) {
                Text(row.id)
                if row.detail != nil || row.clock != nil { Text("·").accessibilityHidden(true) }
                switch row.clock {
                case let .down(from, to): Text(timerInterval: from...to, countsDown: true).monospacedDigit()
                case let .up(from): Text(from, style: .timer).monospacedDigit()
                case nil: if let detail = row.detail { Text(detail) }
                }
            }.font(lockScreen ? .caption.bold() : .widgetText(13, bold: true)).widgetAccentable()
                .foregroundStyle(lockScreen ? Color.primary : row == rows.first ? colors.blue : colors.muted)
            HStack(spacing: 5) {
                if row.locked { Image(systemName: "lock").font(.system(size: 12)).foregroundStyle(lockScreen ? Color.primary : colors.muted).accessibilityHidden(true) }
                Text(row.title).font(lockScreen ? .headline : .widgetText(15)).foregroundStyle(lockScreen ? Color.primary : colors.ink)
                    .lineLimit(family == .systemSmall ? 2 : 1)
            }
        }.lineLimit(1).minimumScaleFactor(0.75).frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
            .accessibilityElement(children: .combine)
    }
}
